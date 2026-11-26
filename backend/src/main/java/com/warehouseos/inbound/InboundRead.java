package com.warehouseos.inbound;

import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.ResultPage;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class InboundRead {
    enum Resource {
        PURCHASE_ORDERS("purchase-orders", "inbound.purchase_order", INBOUND_READ, "code, external_id, supplier_id", "status"),
        EXPECTED("expected-receipts", "(SELECT * FROM inbound.purchase_order WHERE status IN ('OPEN','PARTIAL'))",
                INBOUND_READ, "code, external_id, supplier_id", "status"),
        SUPPLIERS("suppliers", """
                (SELECT id, tenant_id, CAST(:warehouse_id AS bigint) AS warehouse_id, code, name, status
                 FROM master.supplier_master WHERE tenant_id = :tenant_id AND status = 'ACTIVE')
                """, INBOUND_READ, "code, name", "status"),
        ITEMS("items", """
                (SELECT i.id, i.tenant_id, a.warehouse_id, i.code, i.name, i.base_uom, i.status
                 FROM master.item_master i JOIN master.item_warehouse a ON a.tenant_id = i.tenant_id AND a.item_id = i.id
                 WHERE i.status = 'ACTIVE' AND a.status = 'ACTIVE')
                """, INBOUND_READ, "code, name", "status"),
        PURCHASE_LINES("purchase-order-lines", "inbound.purchase_order_line", INBOUND_READ,
                "purchase_order_id, item_id, uom", "uom"),
        DELIVERY_SCHEDULES("delivery-schedules", "inbound.purchase_order_schedule", INBOUND_READ,
                "purchase_order_line_id, delivery_date", null),
        ASNS("asns", "inbound.asn", INBOUND_READ, "code, external_id, shipment_reference, purchase_order_id", "status"),
        ASN_LINES("asn-lines", "inbound.asn_line", INBOUND_READ, "asn_id, item_id, uom", "uom"),
        ASN_CARTONS("asn-cartons", "inbound.asn_carton", INBOUND_READ, "asn_id, code", null),
        ASN_PALLETS("asn-pallets", "inbound.asn_pallet", INBOUND_READ, "asn_id, code", null),
        APPOINTMENTS("appointments", "inbound.dock_appointment", INBOUND_READ, "dock_location_id, trailer_reference", "status"),
        SHIPMENTS("shipments", "inbound.inbound_shipment", INBOUND_READ, "code, trailer_reference, asn_id", "status"),
        RECEIPTS("receipts", "inbound.receipt", INBOUND_READ, "code, purchase_order_id, asn_id", "status"),
        RECEIPT_LINES("receipt-lines", "inbound.receipt_line", INBOUND_READ, "receipt_id, item_id, scanned_code, uom", "disposition"),
        EXCEPTIONS("receipt-exceptions", "inbound.receipt_exception", INBOUND_READ, "receipt_id, kind, detail", "status"),
        INSPECTIONS("inspections", "quality.inspection_request", QUALITY_READ, "receipt_id, receipt_line_id, balance_id", "status"),
        INSPECTION_RESULTS("inspection-results", "quality.inspection_result", QUALITY_READ, "inspection_id, outcome", "outcome"),
        PUTAWAY_REQUESTS("putaway-requests", "putaway.putaway_request", PUTAWAY_READ, "balance_id, status", "status"),
        PUTAWAY_TASKS("putaway-tasks", """
                (SELECT t.*, a.request_id, a.balance_id, a.source_location_id, a.destination_location_id, a.quantity,
                        source.code AS source_code, destination.code AS destination_code, d.item_id,
                        item.code AS item_code, lpn.code AS lpn_code
                  FROM task.work_task t JOIN putaway.putaway_assignment a ON a.task_id = t.id
                  JOIN inventory.inventory_balance b ON b.id = a.balance_id
                  JOIN inventory.lpn_detail d ON d.id = b.detail_id
                  JOIN inventory.inventory_lpn lpn ON lpn.id = d.lpn_id
                  JOIN master.item_master item ON item.id = d.item_id
                  JOIN facility.location_master source ON source.id = a.source_location_id
                  JOIN facility.location_master destination ON destination.id = a.destination_location_id)
                """, PUTAWAY_READ, "item_code, lpn_code, destination_code", "status"),
        PUTAWAY_CANDIDATES("putaway-candidates", "putaway.putaway_candidate", PUTAWAY_READ, "request_id, location_id, reason", null),
        PUTAWAY_EXCEPTIONS("putaway-exceptions", "putaway.putaway_exception", PUTAWAY_READ, "request_id, task_id, kind", "kind"),
        STRATEGIES("putaway-strategies", "putaway.putaway_strategy", PUTAWAY_READ, "code, ordering", "status"),
        RULES("putaway-rules", "putaway.putaway_rule", PUTAWAY_READ, "strategy_id, zone_id, priority", "status"),
        LOCATION_PROFILES("location-profiles", """
                (SELECT p.*, l.code, l.name FROM config.location_profile p JOIN facility.location_master l ON l.id = p.location_id)
                """, INBOUND_READ, "location_id, code, name, kind", "status"),
        POLICY_REVISIONS("policy-revisions", "config.receiving_policy", INBOUND_READ, "revision, under_receipt, putaway_order", null),
        LOCATIONS("locations", """
                (SELECT l.id, c.tenant_id, l.warehouse_id, l.zone_id, l.code, l.name
                 FROM facility.location_master l JOIN facility.warehouse_master w ON w.id = l.warehouse_id
                 JOIN tenant.company_master c ON c.id = w.company_id)
                """, INBOUND_READ, "code, name", null),
        ZONES("zones", """
                (SELECT z.id, c.tenant_id, z.warehouse_id, z.code, z.name
                 FROM facility.warehouse_zone z JOIN facility.warehouse_master w ON w.id = z.warehouse_id
                 JOIN tenant.company_master c ON c.id = w.company_id)
                """, INBOUND_READ, "code, name", null),
        DIAGNOSTICS("diagnostics", "inbound.diagnostic_fact", INBOUND_READ, "kind, reference, detail", "kind"),
        BALANCES("inventory-balances", """
                (SELECT b.*, d.item_id, d.lpn_id, lpn.code AS lpn_code, item.code AS item_code, lot.code AS lot_code,
                         lot.expiration_date, loc.code AS location_code,
                         (b.status = 'AVAILABLE' AND profile.kind = 'STORAGE' AND profile.status = 'ACTIVE'
                             AND item.status = 'ACTIVE' AND assignment.status = 'ACTIVE'
                             AND NOT EXISTS (SELECT 1 FROM inventory.inventory_hold h WHERE h.balance_id = b.id
                                 AND h.released_at IS NULL)
                             AND (lot.expiration_date IS NULL OR lot.expiration_date > (now() AT TIME ZONE 'UTC')::date))
                             IS TRUE AS allocation_eligible
                 FROM inventory.inventory_balance b
                 JOIN inventory.lpn_detail d ON d.id = b.detail_id
                 JOIN inventory.inventory_lpn lpn ON lpn.id = d.lpn_id
                 JOIN master.item_master item ON item.id = d.item_id
                 JOIN facility.location_master loc ON loc.id = b.location_id
                 LEFT JOIN inventory.inventory_lot lot ON lot.id = d.lot_id
                 LEFT JOIN master.item_warehouse assignment ON assignment.item_id = d.item_id
                   AND assignment.tenant_id = b.tenant_id AND assignment.warehouse_id = b.warehouse_id
                 LEFT JOIN config.location_profile profile ON profile.location_id = b.location_id)
                """, INVENTORY_READ, "item_code, lpn_code, lot_code, location_code", "status"),
        MOVEMENTS("inventory-transactions", """
                (SELECT tx.*, i.code AS item_code, lpn.code AS lpn_code
                   FROM inventory.inventory_transaction tx
                   JOIN inventory.inventory_balance b ON b.id = tx.balance_id
                   JOIN inventory.lpn_detail d ON d.id = b.detail_id
                   JOIN master.item_master i ON i.id = d.item_id
                   JOIN inventory.inventory_lpn lpn ON lpn.id = d.lpn_id)
                """, INVENTORY_READ, "action, item_code, lpn_code", "action");

        final String path, source, permission, search, status;
        Resource(String path, String source, String permission, String search, String status) {
            this.path = path;
            this.source = source;
            this.permission = permission;
            this.search = search;
            this.status = status;
        }
        static Resource of(String path) {
            for (var resource : values()) if (resource.path.equals(path)) return resource;
            throw new CatalogNotFound("Inbound resource");
        }
    }

    private final OpsDatabase db;

    InboundRead(OpsDatabase db) {
        this.db = db;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ResultPage<Map<String, Object>> list(long tenant, long warehouse, String path, PageRequest page,
            String query, String status, int idleMinutes) {
        var resource = Resource.of(path);
        var scope = db.scope(tenant, warehouse, resource.permission);
        var args = v("q", query == null ? "" : query.strip(), "status", status,
                "limit", page.getPageSize(), "offset", page.getOffset(), "idle", idleMinutes);
        if (resource == Resource.DIAGNOSTICS) {
            args.put("see_tasks", db.can(scope, PUTAWAY_READ));
            args.put("see_quality", db.can(scope, QUALITY_READ) || db.can(scope, INVENTORY_READ));
        }
        String from = " FROM " + resource.source + " record"
                + " WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id"
                + (resource.status == null ? "" : " AND (CAST(:status AS text) IS NULL OR " + resource.status + " = :status)")
                + (resource == Resource.DIAGNOSTICS
                    ? """
                        AND (kind <> 'STUCK_RECEIVING' OR observed_at < now() - (:idle * interval '1 minute'))
                        AND (:see_tasks OR kind NOT IN ('MISSING_PUTAWAY_TASK', 'NO_ELIGIBLE_LOCATION'))
                        AND (:see_quality OR kind <> 'QUARANTINED_INVENTORY')
                        """ : "")
                + " AND strpos(lower(concat_ws(' ', " + resource.search + ")), lower(:q)) > 0";
        long total = db.count("SELECT count(*)" + from, scope, args);
        String ordering = resource == Resource.DIAGNOSTICS ? "observed_at DESC, kind, id DESC" : "id DESC";
        var items = db.rows("SELECT record.*" + from + " ORDER BY " + ordering + " LIMIT :limit OFFSET :offset", scope, args)
                .stream().map(OpsDatabase::present).toList();
        return ResultPage.of(items, page, total);
    }
}
