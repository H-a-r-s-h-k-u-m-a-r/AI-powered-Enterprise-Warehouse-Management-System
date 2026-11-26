package com.warehouseos.inventory;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.InventoryPlacement;
import com.warehouseos.inbound.OpsDatabase;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.inventory.InventoryLedger.code;

@Service
@Profile("local")
class InventoryMovements {
    static final String MOVE = "inventory.move";
    private static final String REQUEST = "inventory.movement_request";
    private static final String LINE = "inventory.movement_line";

    record Plan(@Positive Long balanceId, @Positive Long lpnId, @NotNull @Positive Long destinationLocationId,
            @Positive @Digits(integer=18, fraction=6) BigDecimal quantity, @Size(max=80) String splitLpnCode,
            @Size(max=1000) List<@NotBlank @Size(max=80) String> serials) {}
    record Scan(@Size(max=80) String lpn, @Size(max=80) String destination, @Size(max=500) String notes) {}
    record Transfer(@NotNull @Positive Long destinationWarehouseId, @NotNull @Positive Long itemId,
            @NotBlank @Size(max=100) String externalReference,
            @NotNull @Positive @Digits(integer=18, fraction=6) BigDecimal quantity) {}

    private final OpsDatabase db;
    private final InventoryLedger ledger;
    private final InventoryPlacement placement;

    InventoryMovements(OpsDatabase db, InventoryLedger ledger, InventoryPlacement placement) {
        this.db = db; this.ledger = ledger; this.placement = placement;
    }

    @Transactional
    public JsonNode plan(long tenant, long warehouse, String key, Plan input) {
        var scope = write(tenant, warehouse);
        return db.replay(scope, "INVENTORY_MOVE_PLAN", key, input, () -> plan(scope, input));
    }

    private Map<String, Object> plan(Scope scope, Plan input) {
        if ((input.balanceId() == null) == (input.lpnId() == null)) throw invalid("Select either a balance or a whole LPN.");
        List<Map<String, Object>> positions = input.balanceId() != null ? List.of(ledger.position(scope, input.balanceId())) : db.rows("""
                SELECT * FROM inventory.position WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND lpn_id=:lpn AND quantity>0 ORDER BY id
                """, scope, v("lpn", input.lpnId()));
        if (positions.isEmpty()) throw invalid("This LPN has no on-hand stock in the warehouse.");
        var first = positions.getFirst();
        long lpn = number(first, "lpn_id");
        long source = number(first, "location_id");
        ledger.unlocked(scope, source, null);
        ledger.unlocked(scope, input.destinationLocationId(), null);
        if (source == input.destinationLocationId()) throw invalid("Choose a different destination.");
        if (positions.stream().anyMatch(row -> number(row, "location_id") != source)) throw conflict("The whole LPN is not in a single location.");
        String split = input.splitLpnCode() == null || input.splitLpnCode().isBlank() ? null : code(input.splitLpnCode());
        if (input.lpnId() != null && (input.quantity() != null || split != null || input.serials() != null && !input.serials().isEmpty())) {
            throw invalid("Whole-LPN moves keep all detail rows and their labels.");
        }
        if (input.balanceId() != null && split == null && (input.quantity() != null
                && input.quantity().compareTo(decimal(first, "quantity")) != 0 || db.count("""
                    SELECT count(*) FROM inventory.position WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                      AND lpn_id=:lpn AND quantity>0
                    """, scope, v("lpn", lpn)) > 1)) throw invalid("Use a new LPN code for a partial move.");
        if (split != null && db.count("""
                SELECT count(*) FROM inventory.inventory_lpn WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND code=:code
                """, scope, v("code", split)) > 0) throw conflict("The split LPN code is already registered.");
        var request = db.insert(REQUEST, scope, v("lpn_id", lpn, "source_location_id", source,
                "destination_location_id", input.destinationLocationId(), "split_lpn_code", split,
                "status", "PLANNED", "actor_id", db.actor()));
        long id = number(request, "id");
        for (var position : positions) {
            var item = ledger.requireActiveItem(scope, number(position, "item_id"));
            var quantity = input.quantity() == null ? decimal(position, "quantity") : input.quantity();
            movable(position, quantity);
            var slot = placement.require(scope, position, item, input.destinationLocationId(), quantity);
            var line = db.insert(LINE, scope, v("movement_id", id, "balance_id", position.get("id"),
                    "balance_version", position.get("version"), "destination_location_id", input.destinationLocationId(),
                    "quantity", quantity, "reserved_weight_g", slot.weight(), "reserved_volume_mm3", slot.volume()));
            if (split != null) {
                var labels = input.serials() == null ? List.<String>of() : input.serials().stream().map(InventoryLedger::code).toList();
                if (ledger.tracked(scope, position) && quantity.compareTo(BigDecimal.valueOf(labels.size())) != 0) {
                    throw invalid("Specify one serial per unit in a split of tracked stock.");
                }
                for (String label : labels) db.insert("inventory.movement_serial", scope,
                        v("movement_line_id", line.get("id"), "code", label));
            }
            db.audit("RESERVE", "inventory_movement_line", scope, null, line);
        }
        changed(scope, null, request);
        return request;
    }

    @Transactional
    public Map<String, Object> action(long tenant, long warehouse, long id, String expected, String action, Scan input) {
        var scope = write(tenant, warehouse);
        var before = db.find(REQUEST, scope, id);
        match(expected, number(before, "version"));
        if (!List.of("PLANNED","IN_PROGRESS").contains(before.get("status"))) throw conflict("This movement is closed.");
        long actor = db.actor();
        if (before.get("assigned_actor_id") != null && number(before, "assigned_actor_id") != actor) {
            throw new AccessDeniedException("This movement belongs to another operator.");
        }
        if (action.equals("start")) {
            if (!"PLANNED".equals(before.get("status"))) throw conflict("This movement was already started.");
            var after = db.revise(REQUEST, scope, before, v("status","IN_PROGRESS","assigned_actor_id",actor));
            changed(scope, before, after);
            return present(after);
        }
        String state = switch (action) {
            case "confirm" -> "CONFIRMED";
            case "cancel" -> "CANCELLED";
            case "exception" -> "EXCEPTION";
            default -> throw invalid("Unknown movement command.");
        };
        if ("EXCEPTION".equals(state) && (input == null || input.notes() == null || input.notes().isBlank())) {
            throw invalid("Describe the movement exception.");
        }
        var lines = db.rows("""
                SELECT * FROM inventory.movement_line WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND movement_id=:id AND active ORDER BY id
                """, scope, v("id", id));
        if ("CONFIRMED".equals(state)) {
            if (!"IN_PROGRESS".equals(before.get("status"))) throw conflict("Start the movement before scanning it.");
            confirm(scope, before, lines, input);
        }
        db.execute("""
                UPDATE inventory.movement_line SET active=false WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND movement_id=:id AND active
                """, scope, v("id", id));
        var after = db.revise(REQUEST, scope, before, v("status", state,
                "notes", input == null || input.notes() == null ? null : input.notes().strip()));
        changed(scope, before, after);
        if ("CONFIRMED".equals(state)) db.event("inventory.moved", "inventory_movement", scope, id, after);
        return present(after);
    }

    private void confirm(Scope scope, Map<String, Object> request, List<Map<String, Object>> lines, Scan input) {
        long destination = number(request, "destination_location_id");
        long requestId = number(request, "id");
        ledger.unlocked(scope, number(request, "source_location_id"), null);
        var lpn = db.find("inventory.inventory_lpn", scope, number(request, "lpn_id"));
        var location = db.one("SELECT code FROM facility.location_master WHERE warehouse_id=:warehouse_id AND id=:id",
                scope, v("id", destination), "Destination");
        if (input == null || !code(input.lpn()).equals(lpn.get("code")) || !code(input.destination()).equals(location.get("code"))) {
            throw invalid("Scan the requested LPN and destination.");
        }
        for (var line : lines) {
            var position = ledger.position(scope, number(line, "balance_id"));
            if (number(position, "version") != number(line, "balance_version")
                    || number(position, "location_id") != number(request, "source_location_id")) throw conflict("The source position changed.");
            var qty = decimal(line, "quantity");
            movable(position, qty);
            var item = ledger.requireActiveItem(scope, number(position, "item_id"));
            placement.require(scope, position, item, destination, qty, number(line, "id"));
            if (request.get("split_lpn_code") == null) {
                ledger.move(scope, position, destination, "movement", requestId);
            } else {
                var target = ledger.newLpn(scope, (String) request.get("split_lpn_code"), (String) lpn.get("kind"));
                var balance = ledger.newBalance(scope, destination, number(target, "id"), number(position, "item_id"),
                        (Long) position.get("lot_id"), qty, "AVAILABLE");
                var labels = db.rows("""
                        SELECT code FROM inventory.movement_serial WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                          AND movement_line_id=:id ORDER BY id
                        """, scope, v("id", line.get("id"))).stream().map(row -> (String) row.get("code")).toList();
                ledger.removeSerials(scope, position, qty, labels, number(balance, "detail_id"));
                ledger.change(scope, position, qty.negate(), "SPLIT_OUT", "movement", requestId, number(balance,"id"));
                ledger.record(scope, null, balance, "SPLIT_IN", "movement", requestId, number(position,"id"));
            }
            db.execute("""
                    UPDATE inventory.movement_line SET active=false WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id
                    """, scope, v("id", line.get("id")));
        }
    }

    private void movable(Map<String, Object> position, BigDecimal qty) {
        if (!"AVAILABLE".equals(position.get("status")) || decimal(position,"held_quantity").signum() > 0
                || decimal(position,"reserved_quantity").signum() > 0 || qty.signum() <= 0
                || qty.compareTo(decimal(position,"quantity")) > 0 || !"STORAGE".equals(position.get("location_kind"))) {
            throw conflict("A movement needs uncommitted, unheld stock at a storage location.");
        }
    }

    @Transactional
    public Map<String, Object> transfer(long tenant, long warehouse, Transfer input) {
        var to = db.scope(tenant, input.destinationWarehouseId(), MOVE);
        var from = write(tenant, warehouse);
        if (to.warehouseId().equals(from.warehouseId())) throw invalid("A transfer needs a different warehouse.");
        ledger.requireActiveItem(from, input.itemId());
        ledger.requireActiveItem(to, input.itemId());
        var row = db.insert("inventory.transfer_request", from, v("destination_warehouse_id", to.warehouseId(),
                "destination_company_id", to.companyId(), "item_id", input.itemId(), "external_reference", input.externalReference().strip(),
                "quantity", input.quantity(), "status", "DRAFT", "actor_id", db.actor()));
        db.audit("DRAFT", "inventory_transfer", from, null, row);
        return present(row);
    }

    private void changed(Scope scope, Map<String, Object> before, Map<String, Object> row) {
        db.insert("inventory.movement_history", scope, v("movement_id", row.get("id"), "status", row.get("status"),
                "actor_id", db.actor(), "correlation_id", db.correlation()));
        db.audit((String) row.get("status"), "inventory_movement", scope, before, row);
    }

    private Scope write(long tenant, long warehouse) {
        var scope = db.scope(tenant, warehouse, MOVE);
        db.lock(scope);
        return scope;
    }
}
