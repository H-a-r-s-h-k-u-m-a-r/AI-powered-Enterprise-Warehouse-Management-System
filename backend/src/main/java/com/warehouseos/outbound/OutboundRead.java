package com.warehouseos.outbound;

import java.util.List;
import java.util.Map;
import java.time.LocalDate;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.inbound.OpsDatabase;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.outbound.OutboundData.*;

@Service
@Profile("local")
class OutboundRead {
    static final String BATCH_QUERY = """
            SELECT b.*,
                count(r.id) FILTER (WHERE r.status='IMPORTED') AS imported_count,
                count(r.id) FILTER (WHERE r.status='DUPLICATE') AS duplicate_count,
                count(r.id) FILTER (WHERE r.status='FAILED') AS failed_count,
                count(r.id) FILTER (WHERE r.status='PENDING') AS pending_count,
                CASE WHEN count(r.id) FILTER (WHERE r.status='PENDING')>0 THEN 'PROCESSING'
                     WHEN count(r.id) FILTER (WHERE r.status='FAILED')>0 THEN 'COMPLETED_WITH_ERRORS'
                     ELSE 'COMPLETED' END AS status
              FROM outbound.order_import_batch b LEFT JOIN outbound.order_import_record r ON r.batch_id=b.id
            """;
    private static final String ORDERS = """
            (SELECT o.id,o.tenant_id,o.warehouse_id,o.code,o.source_system,o.external_reference,o.order_type,o.priority,
                    o.service_level,o.customer_id,o.store_id,o.supplier_id,o.destination_warehouse_id,o.destination_address_id,
                    o.route_id,o.event_code,o.requested_ship_date,o.late_ship_date,o.delivery_date,o.delivery_instructions,
                    o.status,o.validated_at,o.version,o.created_at,o.updated_at,o.actor_id,o.correlation_id,
                    a.destination_code,a.name AS destination_name,route.route_code,priority.rank AS priority_rank,
                    customer.code AS customer,store.code AS store,supplier.code AS supplier,
                    CASE WHEN e.id IS NULL OR e.order_version<>o.version OR e.policy_revision<>policy.revision
                          OR e.planning_date<>(statement_timestamp() AT TIME ZONE policy.time_zone)::date THEN 'UNEVALUATED'
                         WHEN e.eligible THEN 'ELIGIBLE' ELSE 'BLOCKED' END AS eligibility,
                    e.created_at AS evaluated_at,e.policy_revision AS evaluated_policy_revision,
                    greatest((statement_timestamp() AT TIME ZONE policy.time_zone)::date -
                        (o.created_at AT TIME ZONE policy.time_zone)::date,0) AS age_days,policy.age_warning_days
               FROM outbound.outbound_order o
               JOIN config.outbound_policy_effective policy ON policy.tenant_id=o.tenant_id AND policy.warehouse_id=o.warehouse_id
               JOIN outbound.order_priority priority ON priority.code=o.priority
               LEFT JOIN master.customer_master customer ON customer.id=o.customer_id
               LEFT JOIN master.store_master store ON store.id=o.store_id
               LEFT JOIN master.supplier_master supplier ON supplier.id=o.supplier_id
               LEFT JOIN LATERAL (SELECT * FROM outbound.order_address a WHERE a.order_id=o.id ORDER BY order_version DESC LIMIT 1) a ON true
               LEFT JOIN LATERAL (SELECT r.route_code FROM outbound.order_route r WHERE r.order_id=o.id
                    AND r.order_version=a.order_version) route ON true
               LEFT JOIN LATERAL (SELECT * FROM outbound.order_eligibility_result e WHERE e.order_id=o.id ORDER BY e.id DESC LIMIT 1) e ON true)
            """;

    record Filters(@Size(max=100) String q,@Size(max=32) String status,@Positive Long parent,@Size(max=24) String orderType,
            @Size(max=60) String route,@Size(max=60) String destination,@Size(max=60) String eventCode,
            @Size(max=16) String priority, LocalDate requestedShipDate,LocalDate lateShipDate,
            @Pattern(regexp="ELIGIBLE|BLOCKED|UNEVALUATED") String eligibility,
            @Pattern(regexp="recent|priority|requested|late|code") String sort) {}

    enum Resource {
        ORDER("orders",ORDERS,"code, external_reference, order_type, destination_code, destination_name, route_code, event_code","status",null),
        AGED("aged-orders","(SELECT * FROM "+ORDERS+" p WHERE status='OPEN' AND age_days>=age_warning_days)",
                "code, external_reference, order_type, destination_code, route_code, event_code","status",null),
        ELIGIBLE("wave-eligible-orders","(SELECT * FROM "+ORDERS+" p WHERE status='OPEN' AND eligibility='ELIGIBLE')",
                "code, external_reference, order_type, destination_code, route_code, event_code","status",null),
        DASHBOARD("dashboard","""
                (SELECT min(id) AS id,tenant_id,warehouse_id,status,count(*) AS order_count,
                  count(*) FILTER (WHERE eligibility='ELIGIBLE') AS eligible_count,
                  count(*) FILTER (WHERE status='OPEN' AND age_days>=age_warning_days) AS aged_count
                """+" FROM "+ORDERS+" p GROUP BY tenant_id,warehouse_id,status)","status","status",null),
        LINE("lines","""
              (SELECT l.*,f.planned_quantity,f.allocated_quantity,f.picked_quantity,f.packed_quantity,f.shipped_quantity,
                      f.cancelled_quantity,f.split_quantity,COALESCE(b.quantity,0) AS backordered_quantity,
                      f.ordered_quantity-f.cancelled_quantity-f.split_quantity-f.allocated_quantity-f.planned_quantity AS remaining_quantity,
                      o.code AS order_code
                 FROM outbound.outbound_order_line l JOIN outbound.order_fulfillment f ON f.line_id=l.id
                 JOIN outbound.outbound_order o ON o.id=l.order_id
                 LEFT JOIN outbound.order_backorder b ON b.line_id=l.id AND b.status='OPEN')
              ""","order_code, line_reference, item_code, lot_code","status","order_id"),
        HOLDS("holds","""
              (SELECT h.*, o.code AS order_code, r.code AS reason_code,
                    CASE WHEN h.released_at IS NULL THEN 'ACTIVE' ELSE 'RELEASED' END AS status
                 FROM outbound.order_hold h JOIN outbound.outbound_order o ON o.id=h.order_id
                 JOIN master.reason_code r ON r.id=h.reason_code_id)
              ""","order_code, reason_code, notes","status","order_id"),
        EXCEPTIONS("exceptions","""
              (SELECT e.*, o.code AS order_code FROM outbound.order_exception e JOIN outbound.outbound_order o ON o.id=e.order_id)
              ""","order_code, diagnostic_code, detail","status","order_id"),
        BACKORDERS("backorders","""
              (SELECT b.*,o.code AS order_code,l.item_code,l.base_uom FROM outbound.order_backorder b
                 JOIN outbound.outbound_order o ON o.id=b.order_id JOIN outbound.outbound_order_line l ON l.id=b.line_id)
              ""","order_code, item_code, notes","status","order_id"),
        HISTORY("history","""
              (SELECT h.*,o.code AS order_code FROM outbound.order_status_history h JOIN outbound.outbound_order o ON o.id=h.order_id)
              ""","order_code, action, status, correlation_id","status","order_id"),
        SPLITS("splits","outbound.order_split","order_id, child_order_id, correlation_id",null,"order_id"),
        ADDRESS("address-snapshots","outbound.order_address","destination_code, name, city",null,"order_id"),
        ROUTE("route-snapshots","outbound.order_route","route_code, order_id",null,"order_id"),
        CANCELLATIONS("cancellations","outbound.order_cancellation","order_id, reason_code_id, notes",null,"order_id"),
        ELIGIBILITY("eligibility-history","""
              (SELECT e.id,e.tenant_id,e.warehouse_id,e.order_id,e.order_version,e.eligible,e.planning_date,e.policy_revision,
                    e.actor_id,e.correlation_id,e.created_at,e.decisions::text AS decision_detail,o.code AS order_code
                 FROM outbound.order_eligibility_result e
                 JOIN outbound.outbound_order o ON o.id=e.order_id)
              ""","order_code, policy_revision, correlation_id",null,"order_id"),
        BATCHES("import-batches","("+BATCH_QUERY+" GROUP BY b.id)","source_system, control_reference, correlation_id","status",null,IMPORT),
        RECORDS("import-records","""
              (SELECT r.id,r.tenant_id,r.warehouse_id,r.batch_id,r.row_number,r.external_reference,r.order_id,r.status,r.attempt,
                      r.payload::text AS source_record,r.version,r.correlation_id,r.created_at
                 FROM outbound.order_import_record r)
              ""","external_reference, row_number, batch_id","status","batch_id",IMPORT),
        ERRORS("import-errors","outbound.order_import_error","diagnostic_code, detail, batch_id, record_id",null,"batch_id",IMPORT),
        ITEMS("items","""
              (SELECT i.id,i.tenant_id,w.warehouse_id,i.code,i.name,i.base_uom FROM master.item_master i
                 JOIN master.item_warehouse w ON w.tenant_id=i.tenant_id AND w.item_id=i.id
                 WHERE i.status='ACTIVE' AND w.status='ACTIVE')
              ""","code, name",null,null),
        CUSTOMERS("customers",active("customer_master"),"code, name",null,null),
        STORES("stores",active("store_master"),"code, name",null,null),
        SUPPLIERS("suppliers",active("supplier_master"),"code, name",null,null),
        ADDRESSES("destinations",active("address_master"),"code, name",null,null),
        ROUTES("routes",active("route_master"),"code, name",null,null),
        TYPES("types",definition("order_type"),"code, name",null,null),
        PRIORITIES("priorities",definition("order_priority"),"code, name",null,null),
        SERVICE_LEVELS("service-levels",definition("order_service_level"),"code, name",null,null),
        REASONS("reason-codes","""
              (SELECT id,tenant_id,CAST(:warehouse_id AS bigint) AS warehouse_id,code,name,transaction_type
                 FROM master.reason_code WHERE status='ACTIVE' AND transaction_type IN ('HOLD','CANCELLATION','OTHER'))
              ""","code, name, transaction_type","transaction_type",null),
        POLICY_REVISIONS("policy-revisions","config.outbound_policy","revision, time_zone, shortage_action",null,null),
        DIAGNOSTICS("diagnostics","outbound.diagnostic_finding","diagnostic_code, order_code, business_reference, detail, correlation_id",
                "diagnostic_code","order_id",OutboundData.DIAGNOSTICS);

        final String path,table,search,status,parent,permission;
        Resource(String path,String table,String search,String status,String parent) {
            this(path,table,search,status,parent,READ);
        }
        Resource(String path,String table,String search,String status,String parent,String permission) {
            this.path=path; this.table=table; this.search=search; this.status=status; this.parent=parent; this.permission=permission;
        }

        static Resource from(String path) {
            for (var resource : values()) if (resource.path.equals(path)) return resource;
            throw new CatalogNotFound("Outbound resource");
        }

        private static String active(String table) {
            return "(SELECT id,tenant_id,CAST(:warehouse_id AS bigint) AS warehouse_id,code,name FROM master."+table+
                    " WHERE status='ACTIVE' AND tenant_id=:tenant_id)";
        }

        private static String definition(String table) {
            return "(SELECT code AS id,code,name,CAST(:tenant_id AS bigint) AS tenant_id,CAST(:warehouse_id AS bigint) AS warehouse_id FROM outbound."+table+")";
        }
    }

    private final OpsDatabase db;
    OutboundRead(OpsDatabase db) { this.db = db; }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public ResultPage<Map<String,Object>> list(long tenant,long warehouse,String path,PageRequest page,Filters filters) {
        var resource = Resource.from(path);
        var scope = db.scope(tenant,warehouse,resource.permission);
        String where = " FROM "+resource.table+" r WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id"+
                " AND strpos(lower(concat_ws(' ', "+resource.search+")), lower(:q))>0";
        if (resource.status!=null && filters.status()!=null) where += " AND "+resource.status+"=:status";
        if (resource.parent!=null && filters.parent()!=null) where += " AND "+resource.parent+"=:parent";
        if (resource==Resource.DIAGNOSTICS && !db.can(scope,IMPORT)) where += " AND rule_permission='outbound.diagnostics'";
        var params = v("q",filters.q()==null?"":filters.q().strip(),"status",filters.status(),"parent",filters.parent(),
                "limit",page.getPageSize(),"offset",page.getOffset());
        boolean orders = List.of(Resource.ORDER,Resource.AGED,Resource.ELIGIBLE).contains(resource);
        if (orders) {
            var orderFilters = v("order_type",code(filters.orderType()),"route_code",code(filters.route()),
                    "destination_code",code(filters.destination()),"event_code",code(filters.eventCode()),"priority",code(filters.priority()),
                    "requested_ship_date",filters.requestedShipDate(),"late_ship_date",filters.lateShipDate(),"eligibility",filters.eligibility());
            for (var entry : orderFilters.entrySet()) {
                if (entry.getValue()!=null) {
                    where += " AND "+entry.getKey()+"=:"+entry.getKey();
                    params.put(entry.getKey(),entry.getValue());
                }
            }
        }
        String order = orders ? order(filters.sort()) : "id DESC";
        long count = db.count("SELECT count(*)"+where,scope,params);
        var rows = db.rows("SELECT r.*"+where+" ORDER BY "+order+" LIMIT :limit OFFSET :offset",scope,params);
        return ResultPage.of(rows.stream().map(OpsDatabase::present).toList(),page,count);
    }

    @Transactional(readOnly=true)
    public Map<String,Object> detail(long tenant,long warehouse,String path,long id) {
        var resource = Resource.from(path);
        var scope = db.scope(tenant,warehouse,resource.permission);
        if (resource==Resource.TYPES || resource==Resource.PRIORITIES || resource==Resource.SERVICE_LEVELS) throw new CatalogNotFound("Outbound record");
        String rules = resource==Resource.DIAGNOSTICS && !db.can(scope,IMPORT) ? " AND rule_permission='outbound.diagnostics'" : "";
        return present(db.one("SELECT r.* FROM "+resource.table+" r WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id"+rules,
                scope,v("id",id),"Outbound record"));
    }

    @Transactional(readOnly=true)
    public Map<String,Object> selection(long tenant,long warehouse,List<Long> ids) {
        var scope = db.scope(tenant,warehouse,READ);
        long total = db.count("""
                SELECT count(*) FROM outbound.outbound_order WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id IN (:ids)
                """,scope,v("ids",ids));
        if (total!=ids.size()) throw new CatalogNotFound("Selected warehouse orders");
        var quantities = db.rows("""
                SELECT l.base_uom,
                    sum(f.ordered_quantity-f.cancelled_quantity-f.split_quantity-f.allocated_quantity-f.planned_quantity) AS remaining_quantity,
                    sum(COALESCE(b.quantity,0)) AS backordered_quantity
                  FROM outbound.outbound_order_line l JOIN outbound.order_fulfillment f ON f.line_id=l.id
                  LEFT JOIN outbound.order_backorder b ON b.line_id=l.id AND b.status='OPEN'
                 WHERE l.tenant_id=:tenant_id AND l.warehouse_id=:warehouse_id AND l.order_id IN (:ids)
                 GROUP BY l.base_uom ORDER BY l.base_uom
                """,scope,v("ids",ids)).stream().map(OpsDatabase::present).toList();
        return v("order_count",total,"quantities",quantities);
    }

    private static String order(String type) {
        return switch (type==null ? "recent" : type) {
            case "priority" -> "priority_rank, requested_ship_date, id";
            case "requested" -> "requested_ship_date, priority_rank, id";
            case "late" -> "late_ship_date, priority_rank, id";
            case "code" -> "code,id";
            default -> "id DESC";
        };
    }
}
