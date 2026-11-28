package com.warehouseos.inventory;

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
import com.warehouseos.inbound.OpsDatabase;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
@Transactional(propagation = Propagation.MANDATORY)
public class InventoryLedger {
    private final OpsDatabase db;

    InventoryLedger(OpsDatabase db) {
        this.db = db;
    }

    public Long lot(Scope scope, long item, String code, LocalDate expiry) {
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

    public Map<String, Object> newLpn(Scope scope, String code, String kind) {
        var lpn = db.insert("inventory.inventory_lpn", scope, v("code", code == null
                ? "LPN-" + UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT) : code, "kind", kind));
        db.audit("CREATE", "inventory_lpn", scope, null, lpn);
        return lpn;
    }

    public Map<String, Object> receive(Scope scope, long location, long lpn, long item, Long lot, BigDecimal quantity,
            List<String> serials, String status, String hold) {
        var balance = newBalance(scope, location, lpn, item, lot, quantity, status);
        long detailId = number(balance, "detail_id");
        for (String serial : serials) {
            var saved = db.insert("inventory.inventory_serial", scope, v("detail_id", detailId, "item_id", item, "code", serial));
            db.audit("CREATE", "inventory_serial", scope, null, saved);
        }
        if (hold != null) hold(scope, number(balance, "id"), hold);
        record(scope, null, balance, "RECEIVE", null, null, null);
        return balance;
    }

    public Map<String, Object> move(Scope scope, Map<String, Object> before, long destination) {
        return move(scope, before, destination, null, null);
    }

    Map<String, Object> move(Scope scope, Map<String, Object> before, long destination, String reference, Long referenceId) {
        unlocked(scope, number(before, "location_id"), null);
        unlocked(scope, destination, null);
        if (!"AVAILABLE".equals(before.get("status")) || destination == number(before, "location_id")) {
            throw conflict("The stock is held or already at the destination.");
        }
        var position = position(scope, number(before, "id"));
        if (decimal(position, "held_quantity").signum() > 0 || decimal(position, "reserved_quantity").signum() > 0) {
            throw conflict("Held or reserved quantities cannot be moved.");
        }
        var after = db.revise("inventory.inventory_balance", scope, before, v("location_id", destination));
        record(scope, before, after, "MOVE", reference, referenceId, null);
        return after;
    }

    public Map<String, Object> inspection(Scope scope, Map<String, Object> before, boolean passed) {
        unlocked(scope, number(before,"location_id"), null);
        if (!"QUARANTINE".equals(before.get("status"))) throw conflict("This balance is no longer under inspection.");
        long id = number(before, "id");
        var released = db.one("""
                SELECT * FROM inventory.inventory_hold WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                  AND balance_id = :id AND released_at IS NULL
                """, scope, v("id", id), "Inventory hold");
        var afterHold = db.one("""
                UPDATE inventory.inventory_hold SET released_at = clock_timestamp(), released_by=:actor, version=version+1
                WHERE id = :id AND tenant_id = :tenant_id AND warehouse_id = :warehouse_id RETURNING *
                """, scope, v("id", number(released, "id"), "actor", db.actor()), "Inventory hold");
        db.audit("RELEASE", "inventory_hold", scope, released, afterHold);
        holdTransition(scope, afterHold, decimal(before,"quantity"), false);
        if (!passed) hold(scope, id, "INSPECTION_FAILED");
        var after = db.revise("inventory.inventory_balance", scope, before, v("status", passed ? "AVAILABLE" : "BLOCKED"));
        record(scope, before, after, "RESTATUS", null, null, null);
        return after;
    }

    private void hold(Scope scope, long balance, String reason) {
        var hold = db.insert("inventory.inventory_hold", scope,
                v("balance_id", balance, "reason", reason, "actor_id", db.actor()));
        db.audit("CREATE", "inventory_hold", scope, null, hold);
        holdTransition(scope, hold, decimal(db.find("inventory.inventory_balance",scope,balance),"quantity"), true);
    }

    void holdTransition(Scope scope, Map<String,Object> hold, BigDecimal quantity, boolean placed) {
        long id = number(hold,"id");
        db.insert("inventory.hold_history",scope,v("hold_id",id,"action",placed ? "HOLD" : "RELEASE",
                "quantity",quantity,"correlation_id",db.correlation(),"actor_id",db.actor()));
        var payload = present(hold);
        payload.put("quantity",quantity.stripTrailingZeros().toPlainString());
        db.event(placed ? "inventory.held" : "inventory.hold.released","inventory_hold",scope,id,payload);
    }

    Map<String, Object> newBalance(Scope scope, long location, long lpn, long item, Long lot, BigDecimal quantity,
            String status) {
        return newBalance(scope, location, lpn, item, lot, quantity, status, null);
    }

    private Map<String, Object> newBalance(Scope scope, long location, long lpn, long item, Long lot, BigDecimal quantity,
            String status, Object receivedAt) {
        unlocked(scope, location, null);
        var fields = v("lpn_id", lpn, "item_id", item, "lot_id", lot, "received_quantity", quantity);
        if (receivedAt != null) fields.put("created_at", receivedAt);
        var detail = db.insert("inventory.lpn_detail", scope, fields);
        db.audit("CREATE", "lpn_detail", scope, null, detail);
        return db.insert("inventory.inventory_balance", scope,
                v("detail_id", detail.get("id"), "location_id", location, "status", status, "quantity", quantity));
    }

    Map<String, Object> transferExecution(Scope scope, Map<String, Object> source, long destination, long lpn, String status,
            BigDecimal quantity, List<String> serials, String reference, long referenceId) {
        unlocked(scope, number(source, "location_id"), null);
        requireNoMovement(scope, number(source, "id"));
        if (quantity.signum()<=0 || quantity.compareTo(decimal(source, "quantity"))>0) {
            throw conflict("The scanned stock cannot cover the transfer.");
        }
        Long lot = source.get("lot_id") == null ? null : number(source, "lot_id");
        var target = newBalance(scope, destination, lpn, number(source, "item_id"), lot, quantity, status, source.get("received_at"));
        removeSerials(scope, source, quantity, serials, number(target, "detail_id"));
        change(scope, source, quantity.negate(), "SPLIT_OUT", reference, referenceId, number(target, "id"));
        record(scope, null, target, "SPLIT_IN", reference, referenceId, number(source, "id"));
        return target;
    }

    public Map<String,Object> packOutbound(Scope scope, long source, long station, long cartonLpn, BigDecimal quantity,
            List<String> serials, long carton) {
        requireExecution(scope, "execution.pack");
        return transferExecution(scope, outboundPosition(scope, source), station, cartonLpn, "OUTBOUND",
                quantity, serials, "packing", carton);
    }

    public void unpackOutbound(Scope scope, long source, long original, BigDecimal quantity, List<String> serials, long carton) {
        requireExecution(scope, "execution.reopen");
        var from = outboundPosition(scope, source);
        var to = outboundPosition(scope, original);
        if (number(from, "item_id")!=number(to, "item_id") || !java.util.Objects.equals(from.get("lot_id"), to.get("lot_id"))
                || quantity.compareTo(decimal(from, "quantity"))!=0) throw conflict("The carton content no longer matches the original pick.");
        requireNoMovement(scope, source);
        removeSerials(scope, from, quantity, serials, number(to, "detail_id"));
        change(scope, from, quantity.negate(), "SPLIT_OUT", "packing_reverse", carton, original);
        change(scope, to, quantity, "SPLIT_IN", "packing_reverse", carton, source);
    }

    public Map<String,Object> stageOutbound(Scope scope, long balance, long destination, long assignment) {
        requireExecution(scope, "execution.stage");
        var before = outboundPosition(scope, balance);
        unlocked(scope, destination, null);
        requireNoMovement(scope, balance);
        if (number(before, "location_id")==destination || decimal(before, "quantity").signum()<=0) {
            throw conflict("Stage the committed stock to a different location.");
        }
        var after = db.revise("inventory.inventory_balance", scope, before, v("location_id", destination));
        record(scope, before, after, "MOVE", "staging", assignment, null);
        return after;
    }

    public Map<String,Object> moveForLoad(Scope scope,long balance,long destination,long assignment,boolean unload) {
        requireExecution(scope,unload?"shipping.unload":"shipping.load");
        var before=outboundPosition(scope,balance);
        unlocked(scope,destination,null);
        requireNoMovement(scope,balance);
        if (number(before,"location_id")==destination || decimal(before,"quantity").signum()<=0) {
            throw conflict("Loading requires a distinct physical destination and a positive carton balance.");
        }
        var after=db.revise("inventory.inventory_balance",scope,before,v("location_id",destination));
        record(scope,before,after,"MOVE",unload?"unloading":"loading",assignment,null);
        return after;
    }

    public Map<String,Object> shipOutbound(Scope scope,long balance,long fromDock,long cartonLpn,BigDecimal quantity,long confirmation) {
        requireExecution(scope,"shipping.confirm");
        var source=outboundPosition(scope,balance);
        if (number(source,"location_id")!=fromDock || number(source,"lpn_id")!=cartonLpn
                || quantity.signum()<=0 || quantity.compareTo(decimal(source,"quantity"))!=0) {
            throw conflict("Shipment requires the exact loaded carton position.");
        }
        var serials=db.rows("""
                SELECT code FROM inventory.inventory_serial WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND detail_id=:id AND status='STOCK' ORDER BY code
                """,scope,v("id",source.get("detail_id"))).stream().map(row->(String)row.get("code")).toList();
        removeSerials(scope,source,quantity,serials,null);
        change(scope,source,quantity.negate(),"SHIP","shipment_confirmation",confirmation,null);
        return db.one("""
                SELECT * FROM inventory.inventory_transaction WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND balance_id=:balance AND action='SHIP' AND reference_type='shipment_confirmation' AND reference_id=:proof
                """,scope,v("balance",balance,"proof",confirmation),"Shipment ledger transaction");
    }

    void returnPick(Scope scope, Map<String,Object> original, long toteBalance, BigDecimal quantity, List<String> serials, long proof) {
        var from = outboundPosition(scope, toteBalance);
        if (number(from, "item_id")!=number(original, "item_id") || !java.util.Objects.equals(from.get("lot_id"), original.get("lot_id"))
                || quantity.compareTo(decimal(from, "quantity"))!=0 || !Boolean.TRUE.equals(original.get("eligible"))) {
            throw conflict("Only the original, fully unpacked pick can return to eligible stock.");
        }
        requireNoMovement(scope, toteBalance);
        requireNoMovement(scope, number(original, "id"));
        removeSerials(scope, from, quantity, serials, number(original, "detail_id"));
        change(scope, from, quantity.negate(), "SPLIT_OUT", "picking_reverse", proof, number(original, "id"));
        change(scope, original, quantity, "SPLIT_IN", "picking_reverse", proof, toteBalance);
    }

    private Map<String,Object> outboundPosition(Scope scope, long id) {
        var stock = position(scope, id);
        if (!"OUTBOUND".equals(stock.get("status")) || stock.get("hold_id")!=null || decimal(stock, "reserved_quantity").signum()!=0) {
            throw conflict("The committed outbound position is held or unavailable.");
        }
        unlocked(scope, number(stock, "location_id"), null);
        return stock;
    }

    private void requireExecution(Scope scope, String permission) {
        if (!db.can(scope, permission)) throw new org.springframework.security.access.AccessDeniedException("Outbound stock requires execution permission.");
        db.lock(scope);
    }

    Map<String, Object> position(Scope scope, long balance) {
        return db.find("inventory.position", scope, balance);
    }

    public Map<String, Object> requireActiveItem(Scope scope, long item) {
        var result = db.optional("""
                SELECT i.* FROM master.item_master i JOIN master.item_warehouse assignment
                  ON assignment.tenant_id=i.tenant_id AND assignment.item_id=i.id
                WHERE i.tenant_id=:tenant_id AND i.id=:item AND assignment.warehouse_id=:warehouse_id
                  AND i.status='ACTIVE' AND assignment.status='ACTIVE' FOR SHARE OF i, assignment
                """, scope, v("item", item));
        if (result == null) throw invalid("Choose an active item assigned to the warehouse.");
        return result;
    }

    boolean tracked(Scope scope, Map<String, Object> position) {
        var item = requireActiveItem(scope, number(position, "item_id"));
        return Boolean.TRUE.equals(item.get("serial_controlled")) || db.count("""
                SELECT count(*) FROM inventory.inventory_serial WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND detail_id=:detail AND status='STOCK'
                """, scope, v("detail", position.get("detail_id"))) > 0;
    }

    void removeSerials(Scope scope, Map<String, Object> position, BigDecimal quantity,
            List<String> serials, Long destinationDetail) {
        var labels = serials == null ? List.<String>of() : serials.stream().map(InventoryLedger::code).distinct().toList();
        boolean tracked = tracked(scope, position);
        if (tracked && (quantity.compareTo(BigDecimal.valueOf(labels.size())) != 0
                || serials == null || labels.size() != serials.size())) throw invalid("Supply one unique in-stock serial per base unit.");
        if (!tracked && !labels.isEmpty()) throw invalid("This balance does not contain tracked serials.");
        for (String label : labels) {
            var before = db.optional("""
                    SELECT * FROM inventory.inventory_serial WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND detail_id=:detail AND code=:code AND status='STOCK'
                    """, scope, v("detail", position.get("detail_id"), "code", label));
            if (before == null) throw invalid("A serial is not in the selected balance.");
            var after = db.one("""
                    UPDATE inventory.inventory_serial SET status=:status, detail_id=:detail
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id RETURNING *
                    """, scope, v("status", destinationDetail == null ? "REMOVED" : "STOCK",
                    "detail", destinationDetail == null ? position.get("detail_id") : destinationDetail,
                    "id", before.get("id")), "Stock serial");
            db.audit(destinationDetail == null ? "REMOVE" : "MOVE", "inventory_serial", scope, before, after);
        }
    }

    void registerSerials(Scope scope, Map<String, Object> position, BigDecimal quantity, List<String> labels) {
        if (tracked(scope, position) && quantity.compareTo(BigDecimal.valueOf(labels.size())) != 0) {
            throw invalid("Supply one unique serial per added base unit.");
        }
        if (!labels.isEmpty() && quantity.compareTo(BigDecimal.valueOf(labels.size())) != 0) {
            throw invalid("Serial labels must account for the entire added quantity.");
        }
        for (String label : labels) {
            var row = db.insert("inventory.inventory_serial", scope, v("detail_id", position.get("detail_id"),
                    "item_id", position.get("item_id"), "code", code(label)));
            db.audit("REGISTER", "inventory_serial", scope, null, row);
        }
    }

    static String code(String value) {
        if (value == null || !value.strip().matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,79}")) {
            throw invalid("Use a valid item, location, LPN or serial code.");
        }
        return value.strip().toUpperCase(java.util.Locale.ROOT);
    }

    Map<String, Object> change(Scope scope, Map<String, Object> before, BigDecimal delta, String action,
            String reference, long referenceId, Long peer) {
        return change(scope, before, delta, action, reference, referenceId, peer, null);
    }

    Map<String, Object> change(Scope scope, Map<String, Object> before, BigDecimal delta, String action,
            String reference, long referenceId, Long peer, Long countPlan) {
        unlocked(scope, number(before,"location_id"), countPlan);
        if (!action.equals("SPLIT_OUT")) requireNoMovement(scope, number(before, "id"));
        if (delta.signum() == 0) throw invalid("Stock quantity must change.");
        BigDecimal next = decimal(before, "quantity").add(delta);
        if (next.signum() < 0) throw conflict("The physical quantity would become negative.");
        var after = db.revise("inventory.inventory_balance", scope, before, v("quantity", next));
        record(scope, before, after, action, reference, referenceId, peer);
        return after;
    }

    public void unlocked(Scope scope, long location, Long allowedPlan) {
        if (db.count("""
                SELECT count(*) FROM inventory.count_location WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND location_id=:loc AND locked_at IS NOT NULL AND released_at IS NULL
                    AND plan_id IS DISTINCT FROM CAST(:allowed AS bigint)
                """, scope, v("loc", location, "allowed", allowedPlan)) > 0) {
            throw conflict("An open inventory count locks this location.");
        }
    }

    void requireNoMovement(Scope scope, long balance) {
        if (db.count("""
                SELECT count(*) FROM inventory.movement_line
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND balance_id=:id AND active
                """, scope, v("id", balance)) > 0) throw conflict("Release the active stock movement first.");
    }

    void record(Scope scope, Map<String, Object> before, Map<String, Object> after, String action,
            String reference, Long referenceId, Long peer) {
        long id = number(after, "id");
        var prior = before == null ? BigDecimal.ZERO : decimal(before, "quantity");
        var current = decimal(after, "quantity");
        var delta = current.subtract(prior);
        var movement = db.insert("inventory.inventory_transaction", scope,
                v("balance_id", id, "action", action, "from_location_id", before == null ? null : before.get("location_id"),
                        "to_location_id", after.get("location_id"), "from_status", before == null ? null : before.get("status"),
                        "to_status", after.get("status"), "quantity", delta.signum() == 0 ? current : delta.abs(),
                        "stock_delta", delta, "prior_quantity", prior, "after_quantity", current,
                        "reference_type", reference, "reference_id", referenceId, "peer_balance_id", peer,
                        "actor_id", db.actor(), "correlation_id", db.correlation()));
        db.audit(action, "inventory_balance", scope, before, after);
        db.event("inventory.changed", "inventory_balance", scope, id, movement);
    }
}
