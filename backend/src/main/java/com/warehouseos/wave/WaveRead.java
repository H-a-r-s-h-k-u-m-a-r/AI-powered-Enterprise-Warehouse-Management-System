package com.warehouseos.wave;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.inbound.OpsDatabase;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.wave.WaveData.*;

@RestController
@Profile("local")
@RequestMapping(ROOT)
class WaveRead {
    private static final String WAVE_SOURCE = """
            (SELECT w.*,p.plan_version,p.planned_quantity,p.shortage_quantity,p.weight_g,p.volume_mm3,
                 (SELECT count(*) FROM wave.wave_demand d WHERE d.wave_id=w.id AND d.active) AS line_count,
                 (SELECT count(DISTINCT order_id) FROM wave.wave_demand d WHERE d.wave_id=w.id AND d.active) AS order_count,
                 (SELECT count(*) FROM wave.pick_detail d JOIN task.work_task t ON t.id=d.task_id
                    JOIN wave.allocation_result r ON r.id=d.allocation_id JOIN inventory.reservation a ON a.id=r.reservation_id
                    WHERE d.wave_id=w.id AND t.status='READY' AND r.active AND a.status='ACTIVE'
                       AND a.expires_at>statement_timestamp()) AS ready_tasks,
                 (SELECT count(*) FROM wave.allocation_result r JOIN inventory.reservation a ON a.id=r.reservation_id
                    WHERE r.wave_id=w.id AND r.active AND (a.status<>'ACTIVE' OR a.expires_at<=statement_timestamp())) AS reservation_alerts
              FROM wave.wave_header w LEFT JOIN wave.wave_plan p ON p.id=w.active_plan_id)
            """;
    private static final String MEMBERSHIP = """
            (SELECT d.*,o.code AS order_code,l.line_reference,l.item_code,l.base_uom,w.version AS wave_version,w.status FROM wave.wave_demand d
               JOIN outbound.outbound_order o ON o.id=d.order_id JOIN outbound.outbound_order_line l ON l.id=d.line_id
               JOIN wave.wave_header w ON w.id=d.wave_id
               WHERE d.active)
            """;
    private static final String ORDERS = """
            (SELECT id,tenant_id,warehouse_id,code,order_type,route_code,event_code,destination_code,priority,priority_rank,
                    requested_ship_date,late_ship_date,status,eligibility
             FROM """+" "+WaveMembership.ORDER_SOURCE+" o WHERE status='OPEN')";
    private static final String LINES = """
            (SELECT l.id,l.tenant_id,l.warehouse_id,l.order_id,l.line_reference,l.item_code,l.base_uom,o.code AS order_code,l.status,
               f.ordered_quantity-f.cancelled_quantity-f.split_quantity-f.allocated_quantity-f.planned_quantity
                  -COALESCE(b.quantity,0) AS open_quantity
               FROM outbound.outbound_order_line l JOIN outbound.outbound_order o ON o.id=l.order_id
               JOIN outbound.order_fulfillment f ON f.line_id=l.id
               LEFT JOIN outbound.order_backorder b ON b.line_id=l.id AND b.status='OPEN'
               WHERE o.status='OPEN' AND l.status='OPEN'
                 AND f.ordered_quantity>f.cancelled_quantity+f.split_quantity+f.allocated_quantity+f.planned_quantity+COALESCE(b.quantity,0))
            """;

    record Filters(@Size(max=100) String q,@Size(max=45) String status,@Positive Long waveId,@Positive Long planId,@Positive Long parent,
                   @Size(max=24) String orderType,@Size(max=60) String route,@Size(max=60) String eventCode,@Size(max=60) String destination,
                   @Size(max=16) String priority,LocalDate requestedShipDate,LocalDate lateShipDate,
                   @Pattern(regexp="ELIGIBLE|BLOCKED|UNEVALUATED") String eligibility) {}
    record Selection(@NotEmpty @Size(max=100) List<@NotNull @Positive Long> orderIds) {}

    enum Resource {
        WAVES("waves",WAVE_SOURCE,"code, status","status","id",null,null),
        DASHBOARD("dashboard","(SELECT min(id) AS id,tenant_id,warehouse_id,status,count(*) AS wave_count,"+
                "sum(ready_tasks) AS ready_tasks,sum(reservation_alerts) AS reservation_alerts FROM "+WAVE_SOURCE+
                " w GROUP BY tenant_id,warehouse_id,status)","status","status",null,null,null),
        ORDERS("eligible-orders",WaveRead.ORDERS,"code, route_code, event_code, destination_code","status",null,null,null),
        LINES("order-lines",WaveRead.LINES,"order_code, line_reference, item_code","status",null,null,"order_id"),
        DEMAND("demand",MEMBERSHIP,"order_code,item_code,line_reference",null,"wave_id",null,"order_id"),
        SUMMARY("demand-summary","(SELECT min(id) AS id,tenant_id,warehouse_id,wave_id,item_code,base_uom,sum(quantity) AS quantity "+
                "FROM "+MEMBERSHIP+" p GROUP BY tenant_id,warehouse_id,wave_id,item_code,base_uom)",
                "item_code,base_uom",null,"wave_id",null,null),
        ORDER_MEMBERS("members","(SELECT m.*,o.code AS order_code FROM wave.wave_order m JOIN outbound.outbound_order o ON o.id=m.order_id "+
                "WHERE EXISTS (SELECT 1 FROM wave.wave_demand d WHERE d.wave_id=m.wave_id AND d.order_id=m.order_id AND d.active))",
                "order_code",null,"wave_id",null,null),
        STRATEGIES("strategies","wave.allocation_strategy","code,ordering,packaging",null,null,null,null),
        RULES("allocation-rules","wave.allocation_rule","strategy_id,zone_id",null,null,null,"strategy_id"),
        POLICIES("policies","wave.release_policy","code,shortage_action",null,null,null,null),
        TEMPLATES("templates","(SELECT t.*,r.order_type,r.route_code AS route,r.event_code,r.destination_code AS destination,"+
                "r.priority,r.requested_ship_date,r.late_ship_date,r.start_days,r.end_days FROM wave.wave_template t "+
                "JOIN wave.wave_selection_rule r ON r.template_id=t.id)","code,revision",null,null,null,null),
        TEMPLATE_RULE("selection-rules","wave.wave_selection_rule","order_type,route_code,event_code,destination_code",null,null,null,"template_id"),
        ZONES("zones","(SELECT z.id,CAST(:tenant_id AS bigint) AS tenant_id,z.warehouse_id,z.code,z.name "+
                " FROM facility.warehouse_zone z WHERE z.warehouse_id=:warehouse_id)","code,name",null,null,null,null),
        LOCATIONS("locations","(SELECT p.location_id AS id,p.tenant_id,p.warehouse_id,l.code,l.name FROM config.location_profile p "+
                "JOIN facility.location_master l ON l.id=p.location_id WHERE p.kind='STORAGE' AND p.status='ACTIVE')","code,name",null,null,null,null),
        PICK_LOCATIONS("pick-locations","(SELECT p.*,l.code AS location_code FROM wave.pick_location p "+
                "JOIN facility.location_master l ON l.id=p.location_id)","location_code,revision",null,null,null,"location_id"),
        REASONS("reason-codes","(SELECT id,tenant_id,CAST(:warehouse_id AS bigint) AS warehouse_id,code,name FROM master.reason_code "+
                "WHERE status='ACTIVE' AND transaction_type='OTHER')","code,name",null,null,null,null),
        PLANS("plans","wave.wave_plan","id,plan_version,status","status","wave_id",null,null),
        DETAILS("plan-details","(SELECT d.*,o.code AS order_code,l.item_code FROM wave.plan_detail d "+
                "JOIN outbound.outbound_order o ON o.id=d.order_id JOIN outbound.outbound_order_line l ON l.id=d.line_id)",
                "order_code,item_code",null,"wave_id","plan_id","line_id"),
        CANDIDATES("candidates","(SELECT c.*,l.code AS source_location,p.code AS lpn_code,lot.code AS lot_code "+
                "FROM wave.allocation_candidate c JOIN facility.location_master l ON l.id=c.location_id "+
                "JOIN inventory.inventory_lpn p ON p.id=c.lpn_id LEFT JOIN inventory.inventory_lot lot ON lot.id=c.lot_id)",
                "source_location,lpn_code,lot_code,decision_code","decision_code","wave_id","plan_id","request_id"),
        SHORTAGES("shortages","(SELECT s.*,l.item_code,o.code AS order_code,d.base_uom FROM wave.shortage s "+
                "JOIN wave.plan_detail d ON d.id=s.detail_id JOIN outbound.outbound_order_line l ON l.id=d.line_id "+
                "JOIN outbound.outbound_order o ON o.id=d.order_id)","item_code,order_code,shortage_code","shortage_code","wave_id","plan_id",null),
        REPLENISHMENT("replenishment","(SELECT r.*,l.item_code,d.base_uom FROM wave.replenishment_requirement r "+
                "JOIN wave.shortage s ON s.id=r.shortage_id JOIN wave.plan_detail d ON d.id=s.detail_id "+
                "JOIN outbound.outbound_order_line l ON l.id=d.line_id)","item_code,status","status","wave_id","plan_id",null),
        RELEASES("releases","wave.wave_release","id,request_key,status","status","wave_id","plan_id",null),
        ATTEMPTS("release-attempts","wave.release_attempt","request_key,detail,correlation_id",null,"wave_id",null,null),
        ALLOCATIONS("allocations","(SELECT a.*,c.picking_method,l.code AS source_location,t.code AS lpn_code,b.status AS reservation_status,"+
                "b.expires_at FROM wave.allocation_result a JOIN wave.allocation_candidate c ON c.id=a.candidate_id "+
                "JOIN inventory.reservation b ON b.id=a.reservation_id JOIN facility.location_master l ON l.id=c.location_id "+
                "JOIN inventory.inventory_lpn t ON t.id=c.lpn_id)",
                "reservation_id,source_location,lpn_code,picking_method","reservation_status","wave_id","plan_id","release_id"),
        TASKS("tasks","(SELECT d.*,t.status,t.priority,t.task_type,t.version,a.order_id,a.line_id,a.reservation_id,"+
                "CASE WHEN t.status='READY' AND (NOT a.active OR r.status<>'ACTIVE' OR r.expires_at<=statement_timestamp()) "+
                "THEN 'RESERVATION_UNAVAILABLE' ELSE t.status END AS effective_status,"+
                "l.code AS source_location,p.code AS lpn_code FROM wave.pick_detail d JOIN task.work_task t ON t.id=d.task_id "+
                "JOIN wave.allocation_result a ON a.id=d.allocation_id JOIN inventory.reservation r ON r.id=a.reservation_id "+
                "JOIN facility.location_master l ON l.id=d.location_id "+
                "JOIN inventory.inventory_lpn p ON p.id=d.lpn_id)","task_id,source_location,lpn_code,picking_method","effective_status","wave_id",null,null),
        HISTORY("history","wave.wave_history","action,status,notes,correlation_id","status","wave_id",null,null),
        EXCEPTIONS("exceptions","wave.wave_exception","diagnostic_code,detail,correlation_id","diagnostic_code","wave_id",null,null),
        DIAGNOSTIC("diagnostics","wave.diagnostic_finding","diagnostic_code,wave_code,detail,correlation_id","diagnostic_code","wave_id","plan_id",null);

        final String path,source,search,status,wave,plan,parent;
        Resource(String path,String source,String search,String status,String wave,String plan,String parent) {
            this.path=path;this.source=source;this.search=search;this.status=status;this.wave=wave;this.plan=plan;this.parent=parent;
        }
        static Resource of(String path) {
            for (var resource : values()) if (resource.path.equals(path)) return resource;
            throw new CatalogNotFound("Wave resource");
        }
        String permission() { return this==DIAGNOSTIC?DIAGNOSTICS:READ; }
    }

    private final OpsDatabase db;
    WaveRead(OpsDatabase db) { this.db=db; }

    @GetMapping("/{resource}")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    ResultPage<Map<String,Object>> list(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable String resource,
            @Valid @ModelAttribute CatalogPagination pagination,@Valid @ModelAttribute Filters filters) {
        var kind=Resource.of(resource);
        var scope=db.scope(tenant,warehouse,kind.permission());
        var page=pagination.toPageRequest();
        var args=v("q",filters.q()==null?"":filters.q().strip(),"size",page.getPageSize(),"offset",page.getOffset());
        String from=" FROM "+kind.source+" r WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id"+
                " AND strpos(lower(concat_ws(' ', "+kind.search+")),lower(:q))>0";
        from+=filter(args,kind.status,filters.status());
        from+=filter(args,kind.wave,filters.waveId());
        from+=filter(args,kind.plan,filters.planId());
        from+=filter(args,kind.parent,filters.parent());
        if (kind==Resource.ORDERS) {
            from+=filter(args,"order_type",code(filters.orderType()))+filter(args,"route_code",code(filters.route()))+
                    filter(args,"event_code",code(filters.eventCode()))+filter(args,"destination_code",code(filters.destination()))+
                    filter(args,"priority",code(filters.priority()))+filter(args,"requested_ship_date",filters.requestedShipDate())+
                    filter(args,"late_ship_date",filters.lateShipDate())+filter(args,"eligibility",filters.eligibility());
        }
        long count=db.count("SELECT count(*)"+from,scope,args);
        String order=kind==Resource.ORDERS?"priority_rank,requested_ship_date,id":kind==Resource.CANDIDATES?"rank,id":"id DESC";
        return ResultPage.of(db.rows("SELECT r.*"+from+" ORDER BY "+order+" LIMIT :size OFFSET :offset",scope,args)
                .stream().map(OpsDatabase::present).toList(),page,count);
    }

    @GetMapping("/{resource}/{id}")
    @Transactional(readOnly=true)
    Map<String,Object> detail(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable String resource,
            @PathVariable @Positive long id) {
        var kind=Resource.of(resource);
        var scope=db.scope(tenant,warehouse,kind.permission());
        return present(db.one("SELECT r.* FROM "+kind.source+" r WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id",
                scope,v("id",id),"Wave record"));
    }

    @PostMapping("/selection-summary")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> selection(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@Valid @RequestBody Selection input) {
        var scope=db.scope(tenant,warehouse,READ);
        var args=v("ids",input.orderIds());
        long count=db.count("SELECT count(*) FROM "+WaveRead.ORDERS+" r WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id"
                +" AND id IN (:ids)",scope,args);
        if (count!=input.orderIds().size()) throw new CatalogNotFound("Selected open orders");
        var rows=db.rows("SELECT item_code,base_uom,sum(open_quantity) AS quantity FROM "+WaveRead.LINES
                +" r WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND order_id IN (:ids)"
                +" GROUP BY item_code,base_uom ORDER BY item_code,base_uom",scope,args);
        return v("order_count",count,"quantities",rows.stream().map(OpsDatabase::present).toList());
    }

    private static String filter(Map<String,Object> args,String column,Object value) {
        if (column==null || value==null) return "";
        args.put(column,value);
        return " AND "+column+"=:"+column;
    }
}
