package com.warehouseos.inventory;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.InventoryPlacement;
import com.warehouseos.inbound.OpsDatabase;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class InventoryCorrections {
    static final String ADJUST = "inventory.adjust";
    static final String APPROVE = "inventory.approve";
    static final String HOLD = "inventory.hold";
    static final String RELEASE = "inventory.release";
    private static final String ADJUSTMENT = "inventory.adjustment";
    private static final String STOCK_HOLD = "inventory.inventory_hold";

    record Line(@NotNull @Positive Long balanceId, @NotNull @Digits(integer=18, fraction=6) BigDecimal delta,
            @Size(max=1000) List<@NotBlank @Size(max=80) String> serials) {}
    record Adjustment(@NotNull @Positive Long reasonCodeId, @NotBlank @Size(max=500) String justification,
            @NotEmpty @Size(max=100) List<@NotNull @Valid Line> lines) {}
    record Hold(@Positive Long balanceId, @Positive Long itemId, @Positive Long locationId, @Positive Long lpnId,
            @Positive Long lotId, @Positive @Digits(integer=18, fraction=6) BigDecimal quantity,
            @NotNull @Positive Long reasonCodeId, @NotBlank @Size(max=500) String justification) {}

    private final OpsDatabase db;
    private final InventoryLedger ledger;
    private final InventoryPolicy policy;
    private final InventoryPlacement placement;

    InventoryCorrections(OpsDatabase db, InventoryLedger ledger, InventoryPolicy policy, InventoryPlacement placement) {
        this.db = db; this.ledger = ledger; this.policy = policy; this.placement = placement;
    }

    @Transactional
    public JsonNode request(long tenant, long warehouse, String key, Adjustment input) {
        var scope = write(tenant, warehouse, ADJUST);
        return db.replay(scope, "INVENTORY_ADJUSTMENT", key, input, () -> request(scope, input, false));
    }

    Map<String, Object> request(Scope scope, Adjustment input, boolean forceApproval) {
        return request(scope, input, forceApproval, db.actor());
    }

    Map<String, Object> request(Scope scope, Adjustment input, boolean forceApproval, long requester) {
        reason(scope, input.reasonCodeId(), "ADJUSTMENT");
        var configuration = policy.latest(scope);
        var threshold = configuration == null ? BigDecimal.ZERO : decimal(configuration, "adjustment_threshold");
        var amount = input.lines().stream().map(line -> line.delta().abs()).reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean requiresApproval = forceApproval || amount.compareTo(threshold) > 0;
        var header = db.insert(ADJUSTMENT, scope, v("reason_code_id", input.reasonCodeId(),
                "justification", input.justification().strip(), "status", requiresApproval ? "PENDING" : "APPROVED",
                "approval_required", requiresApproval, "actor_id", requester));
        var seen = new HashSet<Long>();
        long id = number(header, "id");
        for (var entry : input.lines()) {
            if (!seen.add(entry.balanceId()) || entry.delta().signum() == 0) throw invalid("Each balance needs one nonzero correction.");
            var before = ledger.position(scope, entry.balanceId());
            ledger.requireActiveItem(scope, number(before, "item_id"));
            var row = db.insert("inventory.adjustment_line", scope, v("adjustment_id", id, "balance_id", entry.balanceId(),
                    "item_id", before.get("item_id"), "location_id", before.get("location_id"), "lpn_id", before.get("lpn_id"),
                    "lot_id", before.get("lot_id"), "balance_version", before.get("version"), "requested_delta", entry.delta(),
                    "prior_quantity", before.get("quantity")));
            for (String serial : entry.serials() == null ? List.<String>of() : entry.serials()) {
                db.insert("inventory.adjustment_serial", scope, v("adjustment_line_id", row.get("id"), "code", InventoryLedger.code(serial)));
            }
            db.audit("REQUEST", "inventory_adjustment_line", scope, null, row);
        }
        db.audit("REQUEST", "inventory_adjustment", scope, null, header);
        db.event("inventory.adjustment.requested", "inventory_adjustment", scope, id, header);
        return header;
    }

    @Transactional
    public Map<String, Object> decide(long tenant, long warehouse, long id, String expected, boolean approve) {
        var scope = write(tenant, warehouse, APPROVE);
        var before = db.find(ADJUSTMENT, scope, id);
        match(expected, number(before, "version"));
        return present(decide(scope, before, approve));
    }

    Map<String, Object> decide(Scope scope, Map<String, Object> before, boolean approve) {
        if (!"PENDING".equals(before.get("status"))) throw conflict("This adjustment is not pending approval.");
        long actor = db.actor();
        if (actor == number(before, "actor_id")) throw conflict("A different authorized operator must approve or reject this adjustment.");
        var after = db.revise(ADJUSTMENT, scope, before, v("approver_id", actor, "status", approve ? "APPROVED" : "REJECTED"));
        db.audit(approve ? "APPROVE" : "REJECT", "inventory_adjustment", scope, before, after);
        if (approve) db.event("inventory.adjustment.approved", "inventory_adjustment", scope, number(before, "id"), after);
        return after;
    }

    @Transactional
    public JsonNode execute(long tenant, long warehouse, long id, String expected, String key) {
        var scope = write(tenant, warehouse, ADJUST);
        return db.replay(scope, "INVENTORY_ADJUSTMENT_EXECUTE", key, v("id", id), () -> {
            var before = db.find(ADJUSTMENT, scope, id);
            match(expected, number(before, "version"));
            return execute(scope, before);
        });
    }

    Map<String, Object> execute(Scope scope, Map<String, Object> header) {
        return execute(scope, header, null);
    }

    Map<String, Object> execute(Scope scope, Map<String, Object> header, Long countPlan) {
        if (!"APPROVED".equals(header.get("status"))) throw conflict("An approved adjustment is required.");
        long id = number(header, "id");
        reason(scope, number(header, "reason_code_id"), "ADJUSTMENT");
        var lines = db.rows("""
                SELECT * FROM inventory.adjustment_line WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                 AND adjustment_id=:id ORDER BY id
                """, scope, v("id", id));
        for (var line : lines) {
            var before = ledger.position(scope, number(line, "balance_id"));
            if (number(line, "balance_version") != number(before, "version")) {
                throw conflict("The balance changed after this adjustment was requested. Submit a current request.");
            }
            var item = ledger.requireActiveItem(scope, number(before, "item_id"));
            if (!"AVAILABLE".equals(before.get("status"))) throw conflict("Resolve the stock disposition before adjusting it.");
            var delta = decimal(line, "requested_delta");
            var committed = decimal(before, "reserved_quantity").add(decimal(before, "held_quantity"));
            if (decimal(before, "quantity").add(delta).compareTo(committed) < 0) throw conflict("Adjustment would deduct held or reserved stock.");
            var labels = db.rows("""
                    SELECT code FROM inventory.adjustment_serial WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                      AND adjustment_line_id=:id ORDER BY id
                    """, scope, v("id", line.get("id"))).stream().map(row -> (String) row.get("code")).toList();
            if (delta.signum() < 0) ledger.removeSerials(scope, before, delta.abs(), labels, null);
            if (delta.signum() > 0) {
                placement.require(scope, before, item, number(before, "location_id"), delta);
                ledger.registerSerials(scope, before, delta, labels);
            }
            ledger.change(scope, before, delta, "ADJUST", "adjustment", id, null, countPlan);
            db.execute("""
                    UPDATE inventory.adjustment_line SET execution_delta=:delta
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id
                    """, scope, v("delta", delta, "id", line.get("id")));
        }
        var after = db.revise(ADJUSTMENT, scope, header, v("status", "EXECUTED", "executed_at", OffsetDateTime.now(ZoneOffset.UTC)));
        db.audit("EXECUTE", "inventory_adjustment", scope, header, after);
        db.event("inventory.adjusted", "inventory_adjustment", scope, id, v("adjustment_id", id,
                "reason_code_id", header.get("reason_code_id"), "line_count", lines.size(), "status", "EXECUTED"));
        return after;
    }

    @Transactional
    public JsonNode hold(long tenant, long warehouse, String key, Hold input) {
        var scope = write(tenant, warehouse, HOLD);
        return db.replay(scope, "INVENTORY_HOLD", key, input, () -> {
            if (input.balanceId() == null && input.itemId() == null && input.locationId() == null
                    && input.lpnId() == null && input.lotId() == null) throw invalid("Select a balance, item, location, LPN or lot.");
            reason(scope, input.reasonCodeId(), "HOLD");
            var matching = db.rows("""
                    SELECT * FROM inventory.position WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND quantity>0
                      AND (CAST(:balance AS bigint) IS NULL OR id=:balance)
                      AND (CAST(:item AS bigint) IS NULL OR item_id=:item)
                      AND (CAST(:location AS bigint) IS NULL OR location_id=:location)
                      AND (CAST(:lpn AS bigint) IS NULL OR lpn_id=:lpn)
                      AND (CAST(:lot AS bigint) IS NULL OR lot_id=:lot)
                    ORDER BY id
                    """, scope, v("balance", input.balanceId(), "item", input.itemId(), "location", input.locationId(),
                    "lpn", input.lpnId(), "lot", input.lotId()));
            if (matching.isEmpty()) throw invalid("No stock matches this hold scope.");
            if (input.quantity() != null && matching.size() != 1) throw invalid("A partial hold needs exactly one balance.");
            var ids = new java.util.ArrayList<String>();
            for (var position : matching) {
                ledger.requireNoMovement(scope, number(position, "id"));
                if (position.get("hold_id") != null) throw conflict("A scoped balance already has an active hold.");
                var available = decimal(position, "quantity").subtract(decimal(position, "reserved_quantity"));
                var quantity = input.quantity() == null ? decimal(position, "quantity") : input.quantity();
                if (quantity.compareTo(available) > 0) throw conflict("The hold would overlap a live reservation.");
                var row = db.insert(STOCK_HOLD, scope, v("balance_id", position.get("id"), "reason", "MANUAL",
                        "held_quantity", quantity, "reason_code_id", input.reasonCodeId(), "justification", input.justification().strip(),
                        "actor_id", db.actor()));
                recordHold(scope, null, row, true);
                ids.add(String.valueOf(row.get("id")));
            }
            return v("hold_ids", ids, "count", ids.size());
        });
    }

    @Transactional
    public Map<String, Object> release(long tenant, long warehouse, long id, String expected) {
        var scope = write(tenant, warehouse, RELEASE);
        var before = db.find(STOCK_HOLD, scope, id);
        match(expected, number(before, "version"));
        if (!"MANUAL".equals(before.get("reason")) || before.get("released_at") != null) {
            throw conflict("Only an active manual hold can be released here.");
        }
        var after = db.revise(STOCK_HOLD, scope, before, v("released_at", OffsetDateTime.now(ZoneOffset.UTC), "released_by", db.actor()));
        recordHold(scope, before, after, false);
        return present(after);
    }

    private void recordHold(Scope scope, Map<String, Object> before, Map<String, Object> row, boolean placed) {
        db.audit(placed ? "HOLD" : "RELEASE", "inventory_hold", scope, before, row);
        ledger.holdTransition(scope, row, decimal(row,"held_quantity"), placed);
    }

    void reason(Scope scope, long id, String type) {
        if (db.optional("""
                SELECT id FROM master.reason_code WHERE tenant_id=:tenant_id AND id=:id AND status='ACTIVE' AND transaction_type=:type
                """, scope, v("id", id, "type", type)) == null) throw invalid("Choose an active reason code for this operation.");
    }

    private Scope write(long tenant, long warehouse, String permission) {
        var scope = db.scope(tenant, warehouse, permission);
        db.lock(scope);
        return scope;
    }
}
