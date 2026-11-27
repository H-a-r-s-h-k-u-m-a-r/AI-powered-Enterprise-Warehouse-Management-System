package com.warehouseos.execution;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.inbound.OpsDatabase;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.execution.ExecutionData.*;

@RestController
@Profile("local")
@RequestMapping(ExecutionData.ROOT)
class ExecutionRead {
    private static final String TASKS = """
            (SELECT t.*,COALESCE(p.wave_id,r.wave_id) AS wave_id,p.allocation_id,p.picking_method,
                  COALESCE(p.quantity,r.quantity) AS quantity,COALESCE(p.base_uom,i.base_uom) AS base_uom,
                  a.order_id,a.line_id,s.id AS reservation_id,l.code AS source_location,b.code AS source_lpn,
                  i.code AS item_code,lot.code AS lot_code,w.code AS wave_code,u.display_name AS assigned_worker
             FROM task.work_task t LEFT JOIN wave.pick_detail p ON p.task_id=t.id
             LEFT JOIN replenishment.request r ON r.task_id=t.id
             LEFT JOIN wave.wave_header w ON w.id=COALESCE(p.wave_id,r.wave_id)
             LEFT JOIN wave.allocation_result a ON a.id=COALESCE(p.allocation_id,r.allocation_id)
             LEFT JOIN inventory.reservation s ON s.id=a.reservation_id
             LEFT JOIN inventory.inventory_balance balance ON balance.id=COALESCE(r.source_balance_id,s.balance_id)
             LEFT JOIN inventory.lpn_detail detail ON detail.id=balance.detail_id
             LEFT JOIN facility.location_master l ON l.id=balance.location_id LEFT JOIN master.item_master i ON i.id=detail.item_id
             LEFT JOIN inventory.inventory_lpn b ON b.id=detail.lpn_id LEFT JOIN inventory.inventory_lot lot ON lot.id=detail.lot_id
             LEFT JOIN iam.user_profile u ON u.id=t.assigned_actor_id
             WHERE t.task_type IN ('PICK','REPLENISH'))
            """;

    record Filters(@Size(max=100) String q, @Size(max=40) String status, @Positive Long parent,
                   @jakarta.validation.constraints.Pattern(regexp="PICK|REPLENISH") String taskType) {}

    private enum Resource {
        QUEUE("tasks", TASKS, "id,task_type,wave_code,item_code,source_lpn,source_location,assigned_worker", "status", "wave_id", "priority,id"),
        DASHBOARD("dashboard", "(SELECT min(id) AS id,tenant_id,warehouse_id,task_type,status,count(*) AS task_count FROM "
                + TASKS + " summary GROUP BY tenant_id,warehouse_id,task_type,status)", "task_type,status", "status", null, "task_type,status"),
        GROUP("groups", "task.work_group", "code,kind", "kind", "wave_id", "id DESC"),
        REPLENISHMENT("replenishment", """
                (SELECT r.*,t.status AS task_status,t.assigned_actor_id,t.version AS task_version,
                        source.code AS source_location,destination.code AS destination,w.code AS wave_code
                 FROM replenishment.request r JOIN task.work_task t ON t.id=r.task_id
                 JOIN facility.location_master source ON source.id=r.source_location_id
                 JOIN facility.location_master destination ON destination.id=r.destination_location_id
                 JOIN wave.wave_header w ON w.id=r.wave_id)
                """, "source_location,destination,wave_code,id", "status", "wave_id", "id DESC"),
        REPLENISH_HISTORY("replenishment-history", "replenishment.confirmation", "request_id,correlation_id", null, "request_id", "id DESC"),
        LOCATIONS("locations", """
                (SELECT a.*,l.code AS location_code FROM task.execution_location a JOIN facility.location_master l ON l.id=a.location_id)
                """, "location_code,kind", "kind", null, "location_code,id"),
        PICK_FACES("pick-faces", """
                (SELECT p.location_id AS id,p.tenant_id,p.warehouse_id,l.code,l.name FROM config.location_profile p
                  JOIN facility.location_master l ON l.id=p.location_id
                  JOIN LATERAL (SELECT face.pick_face FROM wave.pick_location face
                      WHERE face.tenant_id=p.tenant_id AND face.warehouse_id=p.warehouse_id AND face.location_id=p.location_id
                      ORDER BY face.revision DESC LIMIT 1) latest ON latest.pick_face
                  WHERE p.kind='STORAGE' AND p.status='ACTIVE')
                """, "code,name", null, null, "code,id"),
        WAVES("waves", "wave.execution_progress", "code,status", "status", null, "code,id"),
        ZONES("zones", """
                (SELECT z.*,CAST(:tenant_id AS bigint) AS tenant_id FROM facility.warehouse_zone z WHERE z.warehouse_id=:warehouse_id)
                """, "code,name", null, null, "code,id"),
        REASONS("reasons", """
                (SELECT r.*,CAST(:warehouse_id AS bigint) AS warehouse_id FROM master.reason_code r WHERE r.status='ACTIVE')
                """, "code,name", "transaction_type", null, "code,id"),
        FACILITY_LOCATIONS("facility-locations", """
                (SELECT l.*,CAST(:tenant_id AS bigint) AS tenant_id FROM facility.location_master l WHERE l.warehouse_id=:warehouse_id)
                """, "code,name", null, null, "code,id"),
        CONTAINERS("pick-containers", """
                (SELECT c.*,l.code,loc.code AS location_code FROM picking.container c JOIN inventory.inventory_lpn l ON l.id=c.lpn_id
                JOIN facility.location_master loc ON loc.id=c.location_id)
                """, "code,location_code,order_id", "status", "order_id", "id DESC"),
        PICKS("pick-confirmations", """
                (SELECT p.*,t.status,t.version AS task_version FROM picking.effective_confirmation p JOIN task.work_task t ON t.id=p.task_id)
                """, "scanned_item,base_uom,correlation_id", "status", "task_id", "id DESC"),
        PICK_REVERSALS("pick-reversals", "picking.reversal", "reason,correlation_id", null, "confirmation_id", "id DESC"),
        SHORTS("short-picks", ShortPickExecution.SHORT, "reason,description,correlation_id", "status", "wave_id", "id DESC"),
        SHORT_HISTORY("short-pick-history", ShortPickExecution.RESOLUTION, "action,notes,correlation_id", "action", "short_pick_id", "id DESC"),
        PACK_SESSIONS("packing-sessions", """
                (SELECT s.*,l.code AS station_code,o.code AS order_code FROM packing.station_session s
                JOIN facility.location_master l ON l.id=s.station_location_id JOIN outbound.outbound_order o ON o.id=s.order_id)
                """, "station_code,order_code", "status", "order_id", "id DESC"),
        CARTON_TYPES("carton-types", PackingData.TYPE, "code,length_mm,width_mm,height_mm", null, null, "code,id"),
        PACK_RULES("packing-item-rules", """
                (SELECT r.*,i.code AS item_code FROM packing.item_rule r JOIN master.item_master i ON i.id=r.item_id)
                """, "item_code,hazard_group", null, null, "item_code,id"),
        CARTONS("cartons", """
                (SELECT c.*,l.code,'C-'||c.id AS barcode,loc.code AS location_code,typ.code AS type_code,o.code AS order_code,
                    COALESCE((SELECT sum(content.quantity) FROM packing.effective_content content WHERE content.carton_id=c.id),0) AS packed_units
                FROM packing.carton c JOIN inventory.inventory_lpn l ON l.id=c.lpn_id
                JOIN packing.carton_type typ ON typ.id=c.carton_type_id JOIN facility.location_master loc ON loc.id=c.location_id
                JOIN outbound.outbound_order o ON o.id=c.order_id)
                """, "code,barcode,location_code,type_code,order_code", "status", "session_id", "id DESC"),
        CONTENTS("carton-contents", """
                (SELECT q.*,box.version AS carton_version,box.status,i.code AS item_code,x.base_uom
                  FROM packing.effective_content q JOIN packing.carton box ON box.id=q.carton_id
                  JOIN picking.confirmation x ON x.id=q.pick_confirmation_id JOIN inventory.inventory_balance b ON b.id=q.balance_id
                  JOIN inventory.lpn_detail m ON m.id=b.detail_id JOIN master.item_master i ON i.id=m.item_id)
                """, "item_code,scanned_item,packaging", "status", "carton_id", "id DESC"),
        CARTON_HISTORY("carton-history", "packing.carton_history", "action,notes,correlation_id", "status", "carton_id", "id DESC"),
        PACK_EXCEPTIONS("packing-exceptions", "packing.exception", "code,description,correlation_id", "code", "carton_id", "id DESC"),
        CARTONIZATION("cartonization", "packing.cartonization_plan", "id,session_id,correlation_id", null, "session_id", "id DESC"),
        CANDIDATES("cartonization-candidates", """
                (SELECT c.*,t.code AS type_code FROM packing.cartonization_candidate c JOIN packing.carton_type t ON t.id=c.carton_type_id)
                """, "type_code,verdict", "verdict", "plan_id", "id"),
        LABELS("labels", InternalLabels.LABEL, "barcode,correlation_id", null, null, "id DESC"),
        LABEL_HISTORY("label-history", "packing.label_generation", "action,reason,correlation_id", "action", "request_id", "id DESC"),
        STAGING("staging", """
                (SELECT request.*,b.code AS carton_code,d.code AS destination
                  FROM packing.staging_assignment request JOIN packing.carton c ON c.id=request.carton_id
                  JOIN inventory.inventory_lpn b ON b.id=c.lpn_id JOIN facility.location_master d ON d.id=request.destination_location_id)
                """, "carton_code,destination", "status", "carton_id", "id DESC"),
        STAGING_HISTORY("staging-history", "packing.staging_confirmation", "assignment_id,correlation_id", null, "assignment_id", "id DESC"),
        PROGRESS("wave-progress", "wave.execution_progress", "code,status", "status", null, "id DESC"),
        FINDINGS("diagnostics", "task.execution_finding", "code,entity_type,detail,correlation_id", "code", "wave_id", "observed_at DESC,id DESC"),
        ORDERS("committed-orders", """
                (SELECT o.id,o.tenant_id,o.warehouse_id,o.code,o.status,c.wave_id FROM outbound.outbound_order o
                 JOIN wave.order_commitment c ON c.order_id=o.id AND c.active)
                """, "code,status", "status", "wave_id", "code,id"),
        MEMBERS("group-members", """
                (SELECT m.*,t.priority,t.status,t.task_type,t.assigned_actor_id,t.version AS task_version,
                            t.wave_id,t.item_code,t.source_location,t.source_lpn,t.quantity,t.base_uom
                FROM task.work_group_member m JOIN """+" "+TASKS+" t ON t.id=m.task_id)", "item_code,source_location,source_lpn", "status", "group_id", "position,id"),
        DEPENDENCIES("dependencies", """
                (SELECT d.*,t.status FROM task.execution_dependency d JOIN task.work_task t ON t.id=d.prerequisite_id)
                """, "task_id,prerequisite_id,status", "status", "task_id", "id DESC"),
        EXCEPTIONS("exceptions", "task.execution_exception", "code,description", "code", "task_id", "id DESC"),
        HISTORY("history", """
                (SELECT h.* FROM task.task_status_history h JOIN task.work_task t ON t.id=h.task_id
                 WHERE t.task_type IN ('PICK','REPLENISH'))
                """, "task_id,action,status,correlation_id", "status", "task_id", "id DESC");

        final String path, source, search, status, parent, ordering;

        Resource(String path, String source, String search, String status, String parent, String ordering) {
            this.path = path;
            this.source = source;
            this.search = search;
            this.status = status;
            this.parent = parent;
            this.ordering = ordering;
        }

        static Resource of(String path) {
            for (var resource : values()) if (resource.path.equals(path)) return resource;
            throw new CatalogNotFound("Execution resource");
        }
    }

    private final OpsDatabase db;

    ExecutionRead(OpsDatabase db) {
        this.db = db;
    }

    @GetMapping("/{resource}")
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    ResultPage<Map<String, Object>> list(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable String resource, @Valid @ModelAttribute CatalogPagination pagination, @Valid @ModelAttribute Filters filters) {
        var kind = Resource.of(resource);
        var scope = db.scope(tenant, warehouse, kind==Resource.FINDINGS ? DIAGNOSTICS : READ);
        var page = pagination.toPageRequest();
        var args = v("q", filters.q() == null ? "" : filters.q().strip(), "size", page.getPageSize(), "offset", page.getOffset());
        String from = " FROM " + kind.source + " r WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id"
                + " AND strpos(lower(concat_ws(' ', " + kind.search + ")),lower(:q))>0";
        if (kind.status != null && filters.status() != null && !filters.status().isBlank()) {
            from += " AND " + kind.status + "=:status_filter";
            args.put("status_filter", code(filters.status()));
        }
        if (kind.parent != null && filters.parent() != null) {
            from += " AND " + kind.parent + "=:parent";
            args.put("parent", filters.parent());
        }
        if (kind==Resource.QUEUE && filters.taskType()!=null) {
            from += " AND task_type=:task_type";
            args.put("task_type", filters.taskType());
        }
        long count = db.count("SELECT count(*)" + from, scope, args);
        var rows = db.rows("SELECT r.*" + from + " ORDER BY " + kind.ordering + " LIMIT :size OFFSET :offset", scope, args);
        return ResultPage.of(rows.stream().map(OpsDatabase::present).toList(), page, count);
    }

    @GetMapping("/{resource}/{id}")
    @Transactional(readOnly=true)
    Map<String, Object> detail(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable String resource, @PathVariable @Positive long id) {
        var kind = Resource.of(resource);
        var scope = db.scope(tenant, warehouse, kind==Resource.FINDINGS ? DIAGNOSTICS : READ);
        return present(db.find(kind.source + " resource", scope, id));
    }
}
