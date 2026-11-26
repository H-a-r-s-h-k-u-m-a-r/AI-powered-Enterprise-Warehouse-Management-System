package com.warehouseos.inventory;

import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.iam.Scope;
import com.warehouseos.iam.SessionAccess;
import com.warehouseos.inbound.OpsDatabase;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class InventoryRead {
    enum RecordType {
        SUMMARY("summary", """
                (SELECT tenant_id, warehouse_id, item_id AS id, item_code, base_uom,
                    sum(quantity) AS on_hand, sum(allocatable_quantity) AS available, sum(reserved_quantity) AS reserved,
                    sum(held_quantity) AS held, sum(CASE WHEN location_kind = 'RECEIVING' THEN quantity ELSE 0 END) AS staged
                  FROM inventory.position WHERE quantity > 0 GROUP BY tenant_id, warehouse_id, item_id, item_code, base_uom)
                """, "item_code", null),
        LOCATION("locations", """
                (SELECT min(p.id) AS id, p.location_id, p.tenant_id, p.warehouse_id, p.location_code, p.item_id, p.item_code,p.base_uom,
                    sum(p.quantity) AS on_hand, sum(p.allocatable_quantity) AS available,
                    sum(p.reserved_quantity) AS reserved, sum(p.held_quantity) AS held
                  FROM inventory.position p WHERE p.quantity > 0
                 GROUP BY p.tenant_id,p.warehouse_id,p.location_id,p.location_code,p.item_id,p.item_code,p.base_uom)
                """, "location_code, item_code", null),
        DETAILS("details", "(SELECT * FROM inventory.position WHERE quantity > 0)", "item_code, lpn_code, lot_code, location_code", "status"),
        AVAILABILITY("availability", "(SELECT * FROM inventory.position WHERE allocatable_quantity > 0)", "item_code, lpn_code, lot_code, location_code", "status"),
        LPNS("lpns", """
                (SELECT l.*, COALESCE(sum(p.quantity),0) AS on_hand, count(distinct p.location_id) FILTER (WHERE p.quantity>0) AS locations
                   FROM inventory.inventory_lpn l LEFT JOIN inventory.position p ON p.lpn_id=l.id GROUP BY l.id)
                """, "code, kind", "kind"),
        LOTS("lots", """
                (SELECT l.*, i.code AS item_code, COALESCE(sum(p.quantity),0) AS on_hand
                   FROM inventory.inventory_lot l JOIN master.item_master i ON i.id=l.item_id
                   LEFT JOIN inventory.position p ON p.lot_id=l.id GROUP BY l.id,i.code)
                """, "code, item_code", null),
        SERIALS("serials", """
                (SELECT s.*, p.lpn_code, p.location_code, p.item_code
                   FROM inventory.inventory_serial s JOIN inventory.position p ON p.detail_id=s.detail_id)
                """, "code, lpn_code, location_code, item_code", "status"),
        TRANSACTIONS("transactions", """
                (SELECT t.*, p.item_code, p.lpn_code, p.lot_code
                   FROM inventory.inventory_transaction t JOIN inventory.position p ON p.id=t.balance_id)
                """, "action, item_code, lpn_code, lot_code, reference_id, correlation_id", "action"),
        DEMANDS("demands", "inventory.demand_reference", "source, business_reference, item_id", "source"),
        RESERVATIONS("reservations", """
                (SELECT r.*, d.business_reference, CASE WHEN r.status='ACTIVE' AND r.expires_at<=statement_timestamp()
                    THEN 'STALE' ELSE r.status END AS effective_status
                  FROM inventory.reservation r JOIN inventory.demand_reference d ON d.id=r.demand_id)
                """, "business_reference, item_id, balance_id", "effective_status"),
        RESERVATION_HISTORY("reservation-history", "inventory.reservation_history", "action, reservation_id, correlation_id", "action"),
        ADJUSTMENTS("adjustments", "inventory.adjustment", "id, justification, reason_code_id", "status"),
        ADJUSTMENT_LINES("adjustment-lines", "inventory.adjustment_line", "adjustment_id, balance_id, item_id", null),
        HOLDS("holds", """
                (SELECT h.*, p.item_code, p.lpn_code, p.location_code, p.lot_code,
                        CASE WHEN h.released_at IS NULL THEN 'ACTIVE' ELSE 'RELEASED' END AS status
                  FROM inventory.inventory_hold h JOIN inventory.position p ON p.id=h.balance_id)
                """, "reason, reason_code_id, item_code, lpn_code, location_code, lot_code", "status"),
        HOLD_HISTORY("hold-history", "inventory.hold_history", "hold_id, action, correlation_id", "action"),
        MOVEMENTS("movements", """
                (SELECT m.*, lpn.code AS lpn_code, src.code AS source_code, dst.code AS destination_code
                 FROM inventory.movement_request m JOIN inventory.inventory_lpn lpn ON lpn.id=m.lpn_id
                  JOIN facility.location_master src ON src.id=m.source_location_id
                  JOIN facility.location_master dst ON dst.id=m.destination_location_id)
                """, "lpn_code, source_code, destination_code, id", "status"),
        MOVEMENT_LINES("movement-lines", "inventory.movement_line", "movement_id, balance_id, quantity", null),
        MOVEMENT_HISTORY("movement-history", "inventory.movement_history", "movement_id, status, correlation_id", "status"),
        TRANSFERS("transfers", "inventory.transfer_request", "external_reference, item_id, destination_warehouse_id", "status"),
        STORAGE("storage", """
                (SELECT p.*, l.code AS location_code FROM config.location_profile p
                   JOIN facility.location_master l ON l.id=p.location_id WHERE p.kind='STORAGE' AND p.status='ACTIVE')
                """, "location_code, location_id", "status"),
        STOCK_LOCATIONS("stock-locations", """
                (SELECT l.id,l.id AS location_id,CAST(:tenant_id AS bigint) AS tenant_id,l.warehouse_id,l.code,l.name
                   FROM facility.location_master l WHERE l.warehouse_id=:warehouse_id)
                """, "code, name", null),
        COUNT_LOCATIONS("count-locations", """
                (SELECT l.id,l.id AS location_id,CAST(:tenant_id AS bigint) AS tenant_id,l.warehouse_id,l.code,l.name
                   FROM facility.location_master l WHERE l.warehouse_id=:warehouse_id)
                """, "code, name", null, InventoryCounting.COUNT),
        COUNT_PLANS("count-plans", "inventory.count_plan", "code, kind, id", "status", InventoryCounting.COUNT),
        CYCLE("cycle-plans", "(SELECT * FROM inventory.count_plan WHERE kind='CYCLE')",
                "code, id", "status", InventoryCounting.COUNT),
        PHYSICAL("physical-sessions", """
                (SELECT p.*, s.id AS session_id FROM inventory.count_plan p JOIN inventory.physical_session s ON s.plan_id=p.id)
                """, "code, id, session_id", "status", InventoryCounting.COUNT),
        COUNT_TASKS("count-tasks", """
                (SELECT t.id,t.tenant_id,t.warehouse_id,t.plan_id,t.location_id,t.balance_id,t.counter_id,t.attempt,t.version,t.created_at,
                    loc.code AS location_code, p.lpn_code, p.item_code, c.code AS plan_code,
                    CASE WHEN c.status='CANCELLED' THEN 'CANCELLED' ELSE t.status END AS status
                  FROM inventory.count_task t JOIN inventory.count_plan c ON c.id=t.plan_id
                  JOIN facility.location_master loc ON loc.id=t.location_id LEFT JOIN inventory.position p ON p.id=t.balance_id)
                """, "plan_code, location_code, lpn_code, item_code", "status", InventoryCounting.COUNT),
        COUNT_RESULTS("count-results", "inventory.count_result", "task_id, actor_id, correlation_id", null, InventoryCounting.COUNT),
        VARIANCES("count-variances", """
                (SELECT v.*, t.expected_quantity, r.counted_quantity, r.correlation_id, r.actor_id AS counter_id
                   FROM inventory.count_variance v JOIN inventory.count_task t ON t.id=v.task_id
                   JOIN inventory.count_result r ON r.id=v.result_id)
                """, "task_id, adjustment_id, counter_id", "status", InventoryCorrections.APPROVE),
        SNAPSHOTS("snapshots", "inventory.stock_snapshot", "control_reference, correlation_id", null, InventoryReconciliation.RECONCILE),
        SNAPSHOT_LINES("snapshot-lines", "inventory.snapshot_line", "item_code, base_uom, snapshot_id", null, InventoryReconciliation.RECONCILE),
        RECONCILIATIONS("reconciliations", "inventory.reconciliation_session", "source_system, control_reference, correlation_id", "status", InventoryReconciliation.RECONCILE),
        EXTERNAL_LINES("external-lines", "inventory.external_snapshot_line", "item_reference, uom, session_id", "mapping_status", InventoryReconciliation.RECONCILE),
        RECONCILIATION_DETAILS("reconciliation-details", "inventory.reconciliation_detail", "kind, item_id, session_id", "kind", InventoryReconciliation.RECONCILE),
        RECONCILIATION_EVIDENCE("reconciliation-evidence", "inventory.reconciliation_evidence", "item_id, session_id, transaction_id, receipt_id, correlation_id", null, InventoryReconciliation.RECONCILE),
        AGING("aging", "inventory.aging_position", "item_code, lot_code, lpn_code, location_code", "age_bucket"),
        EXPIRY("expiry-alerts", "inventory.expiry_alert", "item_code, lot_code, lpn_code, location_code", "expiry_status"),
        DIAGNOSTICS("diagnostics", "inventory.diagnostic_finding", "kind, reference, detail, correlation_id", "kind"),
        ITEMS("items", """
                (SELECT i.id,i.tenant_id,w.warehouse_id,i.code,i.name,i.base_uom,i.status
                   FROM master.item_master i JOIN master.item_warehouse w ON w.tenant_id=i.tenant_id AND w.item_id=i.id
                  WHERE i.status='ACTIVE' AND w.status='ACTIVE')
                """, "code, name", "status"),
        COUNT_ITEMS("count-items", """
                (SELECT i.id,i.tenant_id,w.warehouse_id,i.code,i.name,i.base_uom,i.status
                   FROM master.item_master i JOIN master.item_warehouse w ON w.tenant_id=i.tenant_id AND w.item_id=i.id
                  WHERE i.status='ACTIVE' AND w.status='ACTIVE')
                """, "code, name", "status", InventoryCounting.COUNT),
        REASONS("reason-codes", """
                (SELECT id,tenant_id,CAST(:warehouse_id AS bigint) AS warehouse_id,code,name,transaction_type,status
                  FROM master.reason_code WHERE status='ACTIVE' AND transaction_type IN ('ADJUSTMENT','HOLD'))
                """, "code, name, transaction_type", "transaction_type"),
        POLICIES("policy-revisions", "inventory.inventory_policy", "revision", null);

        final String path, source, search, status, permission;
        RecordType(String path, String source, String search, String status) {
            this(path, source, search, status, INVENTORY_READ);
        }
        RecordType(String path, String source, String search, String status, String permission) {
            this.path = path; this.source = source; this.search = search; this.status = status; this.permission = permission;
        }
        static RecordType from(String path) {
            for (var item : values()) if (item.path.equals(path)) return item;
            throw new CatalogNotFound("Inventory resource");
        }

        String parentColumn() {
            return switch (this) {
                case SNAPSHOT_LINES -> "snapshot_id";
                case EXTERNAL_LINES, RECONCILIATION_DETAILS, RECONCILIATION_EVIDENCE -> "session_id";
                case COUNT_TASKS -> "plan_id";
                case COUNT_RESULTS, VARIANCES -> "task_id";
                case RESERVATIONS -> "demand_id";
                case RESERVATION_HISTORY -> "reservation_id";
                case ADJUSTMENT_LINES -> "adjustment_id";
                case MOVEMENT_LINES, MOVEMENT_HISTORY -> "movement_id";
                case HOLD_HISTORY -> "hold_id";
                case DETAILS -> "lpn_id";
                default -> null;
            };
        }
    }

    private final OpsDatabase db;
    private final SessionAccess access;

    InventoryRead(OpsDatabase db, SessionAccess access) {
        this.db = db;
        this.access = access;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ResultPage<Map<String, Object>> list(long tenant, long warehouse, String resource, PageRequest page,
            String query, String status, Long parent) {
        var type = RecordType.from(resource);
        var scope = db.scope(tenant, warehouse, type.permission);
        String from = " FROM " + type.source + " r WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id"
                + " AND strpos(lower(concat_ws(' ', " + type.search + ")), lower(:q)) > 0"
                + (type.status == null ? "" : " AND (CAST(:status AS text) IS NULL OR " + type.status + " = :status)")
                + (type.parentColumn() == null ? "" : " AND (CAST(:parent AS bigint) IS NULL OR " + type.parentColumn() + " = :parent)");
        var params = v("q", query == null ? "" : query.strip(), "status", status, "limit", page.getPageSize(),
                "offset", page.getOffset(), "parent", parent);
        from += diagnosticFilter(type, scope, params);
        String order = switch (type) {
            case AVAILABILITY, EXPIRY -> "expiration_date NULLS LAST, received_at, id";
            case AGING -> "received_at, id";
            default -> "id DESC";
        };
        long total = db.count("SELECT count(*)" + from, scope, params);
        List<Map<String, Object>> rows = db.rows("SELECT r.*" + from + " ORDER BY " + order + " LIMIT :limit OFFSET :offset",
                scope, params).stream().map(OpsDatabase::present).toList();
        return ResultPage.of(rows, page, total);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> detail(long tenant, long warehouse, String resource, long id) {
        var type = RecordType.from(resource);
        var scope = db.scope(tenant, warehouse, type.permission);
        var params = v("id", id);
        return present(db.one("SELECT r.* FROM " + type.source + " r WHERE tenant_id = :tenant_id"
                + " AND warehouse_id = :warehouse_id AND id = :id" + diagnosticFilter(type,scope,params),
                scope, params, "Inventory record"));
    }

    private String diagnosticFilter(RecordType type, Scope scope, Map<String,Object> params) {
        if (type != RecordType.DIAGNOSTICS) return "";
        params.put("rules", access.grants().stream().filter(grant -> grant.covers(scope))
                .map(SessionAccess.Grant::permission).distinct().toList());
        return " AND permission IN (:rules)";
    }
}
