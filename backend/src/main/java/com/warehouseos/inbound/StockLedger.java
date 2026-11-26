package com.warehouseos.inbound;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
@Transactional(propagation = Propagation.MANDATORY)
class StockLedger {
    private final OpsDatabase db;

    StockLedger(OpsDatabase db) {
        this.db = db;
    }

    Long lot(Scope scope, long item, String code, LocalDate expiry) {
        if (code == null) return null;
        var existing = db.optional("""
                SELECT * FROM inventory.inventory_lot WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                  AND item_id = :item AND code = :code
                """, scope, v("item", item, "code", code));
        if (existing == null) {
            var lot = db.insert("inventory.inventory_lot", scope, v("item_id", item, "code", code, "expiration_date", expiry));
            db.audit("CREATE", "inventory_lot", scope, null, lot);
            return number(lot, "id");
        }
        String recorded = existing.get("expiration_date") == null ? null : existing.get("expiration_date").toString();
        if (!java.util.Objects.equals(recorded, expiry == null ? null : expiry.toString())) {
            throw conflict("The lot is already registered with a different expiration date.");
        }
        return number(existing, "id");
    }

    Map<String, Object> newLpn(Scope scope, String code, String kind) {
        var lpn = db.insert("inventory.inventory_lpn", scope, v("code", code == null
                ? "LPN-" + UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT) : code, "kind", kind));
        db.audit("CREATE", "inventory_lpn", scope, null, lpn);
        return lpn;
    }

    Map<String, Object> receive(Scope scope, long location, long lpn, long item, Long lot, BigDecimal quantity,
            List<String> serials, String status, String hold) {
        var detail = db.insert("inventory.lpn_detail", scope,
                v("lpn_id", lpn, "item_id", item, "lot_id", lot, "received_quantity", quantity));
        db.audit("CREATE", "lpn_detail", scope, null, detail);
        long detailId = number(detail, "id");
        for (String serial : serials) {
            var saved = db.insert("inventory.inventory_serial", scope, v("detail_id", detailId, "item_id", item, "code", serial));
            db.audit("CREATE", "inventory_serial", scope, null, saved);
        }
        var balance = db.insert("inventory.inventory_balance", scope,
                v("detail_id", detailId, "location_id", location, "status", status, "quantity", quantity));
        if (hold != null) hold(scope, number(balance, "id"), hold);
        movement(scope, null, balance, "RECEIVE");
        return balance;
    }

    Map<String, Object> move(Scope scope, Map<String, Object> before, long destination) {
        if (!"AVAILABLE".equals(before.get("status")) || destination == number(before, "location_id")) {
            throw conflict("The stock is held or already at the destination.");
        }
        var after = db.revise("inventory.inventory_balance", scope, before, v("location_id", destination));
        movement(scope, before, after, "MOVE");
        return after;
    }

    Map<String, Object> inspection(Scope scope, Map<String, Object> before, boolean passed) {
        if (!"QUARANTINE".equals(before.get("status"))) throw conflict("This balance is no longer under inspection.");
        long id = number(before, "id");
        var released = db.one("""
                SELECT * FROM inventory.inventory_hold WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                  AND balance_id = :id AND released_at IS NULL
                """, scope, v("id", id), "Inventory hold");
        var afterHold = db.one("""
                UPDATE inventory.inventory_hold SET released_at = clock_timestamp()
                WHERE id = :id AND tenant_id = :tenant_id AND warehouse_id = :warehouse_id RETURNING *
                """, scope, v("id", number(released, "id")), "Inventory hold");
        db.audit("RELEASE", "inventory_hold", scope, released, afterHold);
        if (!passed) hold(scope, id, "INSPECTION_FAILED");
        var after = db.revise("inventory.inventory_balance", scope, before, v("status", passed ? "AVAILABLE" : "BLOCKED"));
        movement(scope, before, after, "RESTATUS");
        return after;
    }

    private void hold(Scope scope, long balance, String reason) {
        var hold = db.insert("inventory.inventory_hold", scope,
                v("balance_id", balance, "reason", reason, "actor_id", db.actor()));
        db.audit("CREATE", "inventory_hold", scope, null, hold);
    }

    private void movement(Scope scope, Map<String, Object> before, Map<String, Object> after, String action) {
        long id = number(after, "id");
        var movement = db.insert("inventory.inventory_transaction", scope,
                v("balance_id", id, "action", action, "from_location_id", before == null ? null : before.get("location_id"),
                        "to_location_id", after.get("location_id"), "from_status", before == null ? null : before.get("status"),
                        "to_status", after.get("status"), "quantity", after.get("quantity"),
                        "actor_id", db.actor(), "correlation_id", db.correlation()));
        db.audit(action, "inventory_balance", scope, before, after);
        db.event("inventory.changed", "inventory_balance", scope, id, movement);
    }
}
