package com.warehouseos.execution;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.InventoryPlacement;
import com.warehouseos.inventory.InventoryLedger;
import com.warehouseos.inventory.InventoryReservations;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.execution.ExecutionData.*;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class PickExecution {
    static final String TOTE = "picking.container";
    static final String CONFIRMATION = "picking.confirmation";
    private final ExecutionData data;
    private final ExecutionTasks tasks;
    private final ExecutionLocations locations;
    private final InventoryReservations reservations;
    private final InventoryLedger ledger;
    private final InventoryPlacement placements;

    record Container(@NotBlank @Size(max=80) String code, @NotNull @Positive Long orderId, @NotNull @Positive Long locationId) {}
    record Scan(@NotBlank @Size(max=80) String sourceLocation, @NotBlank @Size(max=80) String sourceLpn,
                @NotBlank @Size(max=80) String item, @Size(max=80) String lot, @NotBlank @Size(max=80) String tote,
                @NotNull @Positive @Digits(integer=18,fraction=6) BigDecimal quantity,
                @Size(max=1000) List<@NotBlank @Size(max=80) String> serials, @Positive Long groupId) {}
    record Reverse(@NotBlank @Size(max=500) String reason, @Size(max=1000) List<@NotBlank @Size(max=80) String> serials) {}

    PickExecution(ExecutionData data, ExecutionTasks tasks, ExecutionLocations locations,
            InventoryReservations reservations, InventoryLedger ledger, InventoryPlacement placements) {
        this.data = data;
        this.tasks = tasks;
        this.locations = locations;
        this.reservations = reservations;
        this.ledger = ledger;
        this.placements = placements;
    }

    @Transactional
    public JsonNode container(long tenant, long warehouse, String key, Container input) {
        var scope = data.lock(tenant, warehouse, PICK);
        return data.db.replay(scope, "PICK_TOTE", key, input, () -> {
            if (data.db.count("""
                    SELECT count(*) FROM wave.order_commitment c JOIN wave.wave_header w ON w.id=c.wave_id
                    WHERE c.tenant_id=:tenant_id AND c.warehouse_id=:warehouse_id AND c.order_id=:order AND c.active AND w.status='RELEASED'
                    """, scope, v("order", input.orderId()))!=1) throw conflict("Select an order committed to a released wave.");
            locations.require(scope, input.locationId(), "PICK_BUFFER");
            var lpn = ledger.newLpn(scope, code(input.code()), "LOOSE");
            var tote = data.add(TOTE, scope, v("order_id", input.orderId(), "lpn_id", lpn.get("id"), "location_id", input.locationId()));
            data.db.audit("CREATE", "pick_container", scope, null, tote);
            tote.put("code", lpn.get("code"));
            return tote;
        });
    }

    @Transactional
    public JsonNode confirm(long tenant, long warehouse, long id, String version, String key, Scan scan) {
        var scope = data.lock(tenant, warehouse, PICK);
        return data.db.replay(scope, "PICK_CONFIRM", key, v("task", id, "scan", scan), () -> {
            var task = tasks.task(scope, id, version);
            if (!"PICK".equals(task.get("task_type")) || !"IN_PROGRESS".equals(task.get("status"))) {
                throw conflict("Start the assigned pick before confirming stock.");
            }
            tasks.owner(scope, task);
            tasks.requireDependencies(scope, id);
            var allocation = allocation(scope, id);
            long reservationId = number(allocation, "reservation_id");
            var source = reservations.waveStock(scope, reservationId, PICK);
            tasks.requireGroup(scope, scan.groupId(), id, number(source, "location_id"));
            var reserved = data.db.find("inventory.reservation", scope, reservationId);
            if (scan.quantity().compareTo(decimal(reserved, "remaining_quantity"))>0) throw conflict("Pick quantity exceeds the outstanding commitment.");
            verifyScan(scope, allocation, source, scan);
            var factor = packaging(scope, allocation, source, scan.quantity(), decimal(reserved, "remaining_quantity"));
            var tote = data.db.one("""
                    SELECT c.* FROM picking.container c JOIN inventory.inventory_lpn l ON l.id=c.lpn_id
                    WHERE c.tenant_id=:tenant_id AND c.warehouse_id=:warehouse_id AND c.order_id=:order AND c.status='OPEN' AND l.code=:code
                    """, scope, v("order", allocation.get("order_id"), "code", code(scan.tote())), "Open tote for this order");
            long destination = number(tote, "location_id");
            var buffer = locations.require(scope, destination, "PICK_BUFFER");
            locations.capacity(scope, buffer, number(source, "item_id"), scan.quantity());
            var before = fulfillment(scope, number(allocation, "line_id"));
            var moved = reservations.pickWave(scope, reservationId, destination, number(tote, "lpn_id"), scan.quantity(), scan.serials(), id);
            var confirmed = data.add(CONFIRMATION, scope, v("wave_id", allocation.get("wave_id"), "allocation_id", allocation.get("id"),
                    "task_id", id, "container_id", tote.get("id"), "source_balance_id", source.get("id"),
                    "destination_balance_id", moved.get("id"), "quantity", scan.quantity(), "base_uom", allocation.get("base_uom"),
                    "scanned_item", code(scan.item()), "pack_factor", factor));
            long updated = data.db.count("SELECT picking.apply_confirmation(:tenant_id,:warehouse_id,:id)",
                    scope, v("id", confirmed.get("id")));
            var after = data.db.find("outbound.order_fulfillment", scope, updated);
            data.db.audit("PICK", "outbound_fulfillment", scope, before, after);
            data.db.audit("CONFIRM", "pick_confirmation", scope, null, confirmed);
            boolean finished = scan.quantity().compareTo(decimal(reserved, "remaining_quantity"))==0;
            var changed = data.transition(scope, task, finished ? "COMPLETE" : "PARTIAL_PICK",
                    v("status", finished ? "COMPLETED" : "IN_PROGRESS"));
            data.event(scope, "pick.confirmed", "pick_confirmation", confirmed);
            if (finished) data.event(scope, "pick.completed", "work_task", changed);
            waveProgress(scope, number(allocation, "wave_id"), "PICK", after);
            var result = present(confirmed);
            result.put("task_version", Long.toString(number(changed, "version")));
            result.put("task_status", changed.get("status"));
            result.put("picked_quantity", present(after).get("picked_quantity"));
            return result;
        });
    }

    @Transactional
    public JsonNode reverse(long tenant, long warehouse, long id, String version, String key, Reverse input) {
        var scope = data.lock(tenant, warehouse, RESOLVE);
        return data.db.replay(scope, "PICK_REVERSE", key, v("confirmation", id, "input", input), () -> {
            var before = data.db.find("picking.effective_confirmation", scope, id);
            long taskId = number(before, "task_id");
            var task = tasks.task(scope, taskId, version);
            if (!List.of("IN_PROGRESS", "COMPLETED").contains(task.get("status"))) {
                throw conflict("Resolve the task state before reversing the pick.");
            }
            if (data.db.count("""
                    SELECT count(*) FROM packing.effective_content WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                       AND pick_confirmation_id=:id
                    """, scope, v("id", id))>0) throw conflict("Return packed contents to the original tote first.");
            var allocation = allocation(scope, taskId);
            long sourceId = number(before, "source_balance_id");
            var source = data.db.find("inventory.position", scope, sourceId);
            var item = ledger.requireActiveItem(scope, number(source, "item_id"));
            BigDecimal quantity = decimal(before, "quantity");
            placements.require(scope, source, item, number(source, "location_id"), quantity);
            var previous = fulfillment(scope, number(allocation, "line_id"));
            reservations.reversePickedWave(scope, number(allocation, "reservation_id"), sourceId,
                    number(before, "destination_balance_id"), quantity, input.serials(), id);
            var reversal = data.add("picking.reversal", scope, v("confirmation_id", id, "quantity", quantity, "reason", input.reason().strip()));
            long fulfillment = data.db.count("SELECT picking.apply_reversal(:tenant_id,:warehouse_id,:id)",
                    scope, v("id", reversal.get("id")));
            var after = data.db.find("outbound.order_fulfillment", scope, fulfillment);
            data.db.audit("REVERSE_PICK", "outbound_fulfillment", scope, previous, after);
            data.db.audit("REVERSE", "pick_confirmation", scope, before, reversal);
            data.transition(scope, task, "REVERSE_PICK", v("status", "READY", "assigned_actor_id", null));
            data.event(scope, "pick.reversed", "pick_reversal", reversal);
            waveProgress(scope, number(allocation, "wave_id"), "REVERSE_PICK", after);
            return reversal;
        });
    }

    Map<String,Object> allocation(Scope scope, long task) {
        return data.db.one("""
                SELECT a.*,p.item_id,p.picking_method,p.base_uom,l.min_shelf_life_days,l.lot_code,o.requested_ship_date,
                       wp.time_zone
                FROM wave.pick_detail p JOIN wave.allocation_result a ON a.id=p.allocation_id
                JOIN wave.wave_header w ON w.id=a.wave_id
                JOIN outbound.outbound_order_line l ON l.id=a.line_id JOIN outbound.outbound_order o ON o.id=a.order_id
                JOIN config.outbound_policy_effective wp ON wp.tenant_id=a.tenant_id AND wp.warehouse_id=a.warehouse_id
                WHERE p.tenant_id=:tenant_id AND p.warehouse_id=:warehouse_id AND p.task_id=:task AND a.active AND w.status='RELEASED'
                """, scope, v("task", task), "Released pick allocation");
    }

    Map<String,Object> fulfillment(Scope scope, long line) {
        return data.db.one("""
                SELECT * FROM outbound.order_fulfillment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND line_id=:id
                """, scope, v("id", line), "Order fulfillment");
    }

    void waveProgress(Scope scope, long wave, String action, Map<String,Object> fulfilled) {
        var payload = present(fulfilled);
        payload.put("schema_version", 1);
        payload.put("action", action);
        payload.put("wave_id", Long.toString(wave));
        data.db.event("wave.execution.progressed", "wave", scope, wave, payload);
    }

    private void verifyScan(Scope scope, Map<String,Object> allocation, Map<String,Object> source, Scan scan) {
        if (!code(scan.sourceLocation()).equals(source.get("location_code")) || !code(scan.sourceLpn()).equals(source.get("lpn_code"))) {
            throw invalid("Scan the committed source location and LPN.");
        }
        verifyItem(scope, number(allocation, "item_id"), (String) source.get("item_code"), code(scan.item()));
        String lot = scan.lot() == null || scan.lot().isBlank() ? null : code(scan.lot());
        if (!java.util.Objects.equals(lot, source.get("lot_code")) || allocation.get("lot_code") != null && !allocation.get("lot_code").equals(lot)) {
            throw invalid("The scanned lot does not match the commitment.");
        }
        var expires = localDate(source.get("expiration_date"));
        var today = java.time.LocalDate.now(java.time.ZoneId.of((String) allocation.get("time_zone")));
        var ship = localDate(allocation.get("requested_ship_date"));
        long days = number(allocation, "min_shelf_life_days");
        if (expires != null && (expires.isBefore((today.isAfter(ship) ? today : ship).plusDays(days)) || !expires.isAfter(today))
                || expires == null && days>0) throw conflict("The reserved lot no longer satisfies shelf life.");
    }

    private BigDecimal packaging(Scope scope, Map<String,Object> allocation, Map<String,Object> source, BigDecimal amount, BigDecimal remaining) {
        String method = (String) allocation.get("picking_method");
        if ("EACH".equals(method)) return null;
        var unit = data.db.optional("""
                SELECT u.base_factor FROM master.item_packaging p JOIN master.item_uom u ON u.id=p.uom_id
                WHERE p.tenant_id=:tenant_id AND p.item_id=:item AND p.kind=:kind AND p.status='ACTIVE' AND u.status='ACTIVE'
                """, scope, v("item", allocation.get("item_id"), "kind", method));
        if (unit == null || amount.remainder(decimal(unit, "base_factor")).signum()!=0) {
            throw invalid("Use the assigned case or pallet packaging multiple.");
        }
        if ("PALLET".equals(method) && (amount.compareTo(remaining)!=0 || amount.compareTo(decimal(source, "quantity"))!=0)) {
            throw invalid("A pallet pick must move the full reserved pallet.");
        }
        return decimal(unit, "base_factor");
    }

    private static java.time.LocalDate localDate(Object value) {
        return value instanceof java.sql.Date date ? date.toLocalDate() : (java.time.LocalDate) value;
    }

    void verifyItem(Scope scope, long item, String sku, String scanned) {
        if (!scanned.equals(sku) && data.db.count("""
                SELECT count(*) FROM master.item_barcode WHERE tenant_id=:tenant_id AND item_id=:item AND status='ACTIVE'
                  AND (upper(value)=:scan OR (:scan ~ '^[0-9]{8,14}$' AND canonical_value='GTIN:'||lpad(:scan,14,'0')))
                """, scope, v("item", item, "scan", scanned))!=1) throw invalid("Scan the assigned item or a registered barcode.");
    }
}
