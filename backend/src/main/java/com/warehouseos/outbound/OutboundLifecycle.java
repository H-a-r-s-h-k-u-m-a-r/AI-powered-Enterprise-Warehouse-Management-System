package com.warehouseos.outbound;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.outbound.OutboundData.*;

@Service
@Profile("local")
class OutboundLifecycle {
    private static final String HOLDS = "outbound.order_hold";
    private static final String BACKORDERS = "outbound.order_backorder";
    private static final String EXCEPTIONS = "outbound.order_exception";

    record Reason(@NotNull @Positive Long reasonCodeId,@NotBlank @Size(max=500) String notes) {}
    record Notes(@NotBlank @Size(max=500) String notes) {}
    record Cancel(@NotNull @Positive Long reasonCodeId,@NotBlank @Size(max=500) String notes,
            @Positive Long lineId,@Positive @Digits(integer=18,fraction=6) BigDecimal quantity) {}
    record Portion(@NotNull @Positive Long lineId,@NotNull @Positive @Digits(integer=18,fraction=6) BigDecimal quantity) {}
    record Split(@NotBlank @Size(max=80) String childCode,@NotNull @Positive Long reasonCodeId,
            @NotBlank @Size(max=500) String notes,@NotEmpty @Size(max=100) List<@NotNull @Valid Portion> lines) {}
    record Defer(@NotNull @Positive Long lineId,@NotNull @Positive @Digits(integer=18,fraction=6) BigDecimal quantity,
            @NotNull LocalDate reviewDate,@NotNull @Positive Long reasonCodeId,@NotBlank @Size(max=500) String notes) {}
    record ExceptionInput(@NotNull @Pattern(regexp="BLOCK|WARNING") String severity,@NotBlank @Size(max=500) String notes) {}

    private final OpsDatabase db;
    private final OutboundData data;
    private final OutboundOrders orders;
    private final OutboundPolicy policy;

    OutboundLifecycle(OpsDatabase db,OutboundData data,OutboundOrders orders,OutboundPolicy policy) {
        this.db=db; this.data=data; this.orders=orders; this.policy=policy;
    }

    @Transactional
    public Map<String,Object> hold(long tenant,long warehouse,long orderId,String version,Reason input) {
        var scope = data.lock(tenant,warehouse,HOLD);
        var order = current(scope,orderId,version);
        data.reason(scope,input.reasonCodeId(),"HOLD");
        var hold = db.insert(HOLDS,scope,v("order_id",orderId,"reason_code_id",input.reasonCodeId(),"notes",input.notes().strip(),
                "actor_id",db.actor(),"correlation_id",db.correlation()));
        data.change(scope,"HOLD","outbound_hold",null,hold);
        var revised = touch(scope,order,(String)order.get("status"),"HOLD",input.reasonCodeId(),input.notes().strip());
        data.event(scope,"held",revised,v("hold_id",hold.get("id"),"reason_code_id",input.reasonCodeId()));
        return present(hold);
    }

    @Transactional
    public Map<String,Object> release(long tenant,long warehouse,long holdId,String version,Notes input) {
        var scope = data.lock(tenant,warehouse,HOLD);
        var before = db.find(HOLDS,scope,holdId);
        match(version,number(before,"version"));
        if (before.get("released_at")!=null) throw conflict("This hold was already released.");
        var order = db.find(ORDER,scope,number(before,"order_id"));
        var after = db.revise(HOLDS,scope,before,v("released_at",now(),"released_by",db.actor(),"release_notes",input.notes().strip()));
        data.change(scope,"RELEASE","outbound_hold",before,after);
        var revised = touch(scope,order,(String)order.get("status"),"RELEASE_HOLD",number(before,"reason_code_id"),input.notes().strip());
        data.event(scope,"hold.released",revised,v("hold_id",holdId,"reason_code_id",before.get("reason_code_id")));
        return present(after);
    }

    @Transactional
    public JsonNode cancel(long tenant,long warehouse,long orderId,String version,String key,Cancel input) {
        var scope = data.lock(tenant,warehouse,CANCEL);
        return db.replay(scope,"OUTBOUND_CANCEL",key,v("order",orderId,"input",input),() -> {
            var order = current(scope,orderId,version);
            noHold(scope,orderId);
            var rules = policy.current(scope);
            var cutoff = (Integer)rules.get("cancellation_days_before_ship");
            if (cutoff!=null && OutboundPolicy.localDate(rules).isAfter(date(order.get("requested_ship_date")).minusDays(cutoff))) {
                throw conflict("Warehouse policy blocks cancellation after its ship-date cutoff.");
            }
            data.reason(scope,input.reasonCodeId(),"CANCELLATION");
            if (input.lineId()==null && input.quantity()!=null) throw invalid("Specify a line for a partial cancellation.");
            var lines = orders.lines(scope,orderId);
            var selected = input.lineId()==null ? lines : List.of(line(lines,input.lineId()));
            int changed = 0;
            for (var line : selected) {
                BigDecimal remaining = decimal(line,"remaining_quantity");
                if (remaining.signum()==0) {
                    if (input.lineId()!=null) throw conflict("The line has no remaining demand.");
                    continue;
                }
                BigDecimal amount = input.quantity()==null ? remaining : input.quantity();
                if (amount.compareTo(remaining)>0) throw conflict("Cancellation exceeds remaining demand.");
                requireWholeSerialUnits(scope,line,amount);
                var deferred = openBackorder(scope,number(line,"id"));
                if (deferred!=null) {
                    if (amount.compareTo(remaining)<0) throw conflict("Reopen the backorder before a partial cancellation.");
                    closeBackorder(scope,deferred,"CANCELLED");
                }
                var evidence = db.insert("outbound.order_cancellation",scope,v("order_id",orderId,"line_id",line.get("id"),
                        "reason_code_id",input.reasonCodeId(),"quantity",amount,"notes",input.notes().strip(),
                        "actor_id",db.actor(),"correlation_id",db.correlation()));
                data.change(scope,"CANCEL","outbound_cancellation",null,evidence);
                fulfill(scope,line,"cancelled_quantity",amount);
                orders.lineState(scope,line,amount.compareTo(remaining)==0?"CANCELLED":(String)line.get("status"),
                        "CANCEL",input.reasonCodeId(),input.notes().strip());
                changed++;
            }
            if (changed==0) throw conflict("The order has no remaining demand.");
            String state = remaining(scope,orderId) ? (String)order.get("status") : "CANCELLED";
            var after = touch(scope,order,state,"CANCEL",input.reasonCodeId(),input.notes().strip());
            data.event(scope,"cancelled",after,v("lines_changed",changed,"reason_code_id",input.reasonCodeId()));
            return present(after);
        });
    }

    @Transactional
    public JsonNode split(long tenant,long warehouse,long orderId,String version,String key,Split input) {
        var scope = data.lock(tenant,warehouse,SPLIT);
        return db.replay(scope,"OUTBOUND_SPLIT",key,v("order",orderId,"input",input),() -> {
            var parent = current(scope,orderId,version);
            noHold(scope,orderId);
            if (!Boolean.TRUE.equals(policy.current(scope).get("allow_split"))) throw conflict("Warehouse policy disables order splitting.");
            data.reason(scope,input.reasonCodeId(),"OTHER");
            String childCode = code(input.childCode());
            if (!childCode.matches("[A-Z0-9][A-Z0-9._-]{0,79}")) throw invalid("Supply a valid child order code.");
            var sourceLines = orders.lines(scope,orderId);
            var seen = new HashSet<Long>();
            var splitLines = new ArrayList<Map<String,Object>>();
            for (var part : input.lines()) {
                if (!seen.add(part.lineId())) throw invalid("Split each line at most once per request.");
                var line = line(sourceLines,part.lineId());
                if (openBackorder(scope,part.lineId())!=null || part.quantity().compareTo(decimal(line,"remaining_quantity"))>0) {
                    throw conflict("Split quantities must be uncommitted and available on the original order.");
                }
                requireWholeSerialUnits(scope,line,part.quantity());
                splitLines.add(v("line_reference",line.get("line_reference"),"item_id",line.get("item_id"),"item_code",line.get("item_code"),
                        "requested_uom",line.get("base_uom"),"base_uom",line.get("base_uom"),"conversion_factor",BigDecimal.ONE,
                        "item_version",line.get("item_version"),"conversion_version",null,"requested_quantity",part.quantity(),
                        "ordered_quantity",part.quantity(),"lot_code",line.get("lot_code"),"min_shelf_life_days",line.get("min_shelf_life_days")));
            }
            var fields = v("code",childCode,"source_system","SPLIT");
            for (String field : List.of("order_type","priority","service_level","customer_id","store_id","supplier_id","route_id",
                    "destination_address_id","destination_warehouse_id","destination_company_id","event_code","requested_ship_date",
                    "late_ship_date","delivery_date","delivery_instructions")) fields.put(field,sqlValue(parent.get(field)));
            var child = orders.insert(scope,fields,splitLines,copySnapshot(scope,orderId),(String)parent.get("status"));
            long childId = number(child,"id");
            var childLines = orders.lines(scope,childId);
            for (int index=0;index<input.lines().size();index++) {
                var part = input.lines().get(index);
                var line = line(sourceLines,part.lineId());
                fulfill(scope,line,"split_quantity",part.quantity());
                var evidence = db.insert("outbound.order_split",scope,v("order_id",orderId,"line_id",part.lineId(),"child_order_id",childId,
                        "child_line_id",childLines.get(index).get("id"),"quantity",part.quantity(),"reason_code_id",input.reasonCodeId(),
                        "notes",input.notes().strip(),"actor_id",db.actor(),"correlation_id",db.correlation()));
                data.change(scope,"SPLIT","outbound_split",null,evidence);
                orders.lineState(scope,line,part.quantity().compareTo(decimal(line,"remaining_quantity"))==0?"SPLIT":(String)line.get("status"),
                        "SPLIT",input.reasonCodeId(),input.notes().strip());
            }
            var after = touch(scope,parent,remaining(scope,orderId)?(String)parent.get("status"):"SPLIT",
                    "SPLIT",input.reasonCodeId(),input.notes().strip());
            data.event(scope,"split",after,v("child_order_id",childId,"reason_code_id",input.reasonCodeId()));
            return v("id",orderId,"child_order_id",childId,"child_code",childCode,"version",after.get("version"));
        });
    }

    @Transactional
    public Map<String,Object> defer(long tenant,long warehouse,long orderId,String version,Defer input) {
        var scope = data.lock(tenant,warehouse,BACKORDER);
        var order = current(scope,orderId,version);
        if (!"OPEN".equals(order.get("status"))) throw conflict("Validate the order before backordering.");
        var rules = policy.current(scope);
        if (!Boolean.TRUE.equals(rules.get("allow_backorder"))) throw conflict("Warehouse policy disables backorders.");
        if (input.reviewDate().isBefore(OutboundPolicy.localDate(rules))) throw invalid("The review date has passed at the warehouse.");
        data.reason(scope,input.reasonCodeId(),"OTHER");
        var line = line(orders.lines(scope,orderId),input.lineId());
        if (!"OPEN".equals(line.get("status")) || input.quantity().compareTo(decimal(line,"remaining_quantity"))>0) {
            throw conflict("Backorder only uncommitted open demand.");
        }
        requireWholeSerialUnits(scope,line,input.quantity());
        var saved = db.insert(BACKORDERS,scope,v("order_id",orderId,"line_id",input.lineId(),"quantity",input.quantity(),
                "review_date",input.reviewDate(),"reason_code_id",input.reasonCodeId(),"notes",input.notes().strip(),
                "status","OPEN","actor_id",db.actor(),"correlation_id",db.correlation()));
        String state = input.quantity().compareTo(decimal(line,"remaining_quantity"))==0 ? "BACKORDERED" : "OPEN";
        orders.lineState(scope,line,state,"BACKORDER",input.reasonCodeId(),input.notes().strip());
        data.change(scope,"BACKORDER","outbound_backorder",null,saved);
        var after = touch(scope,order,"OPEN","BACKORDER",input.reasonCodeId(),input.notes().strip());
        data.event(scope,"backordered",after,v("backorder_id",saved.get("id"),"line_id",input.lineId(),"quantity",input.quantity(),
                "reason_code_id",input.reasonCodeId()));
        return present(saved);
    }

    @Transactional
    public Map<String,Object> reopen(long tenant,long warehouse,long id,String version,Notes input) {
        var scope = data.lock(tenant,warehouse,BACKORDER);
        var before = db.find(BACKORDERS,scope,id);
        match(version,number(before,"version"));
        if (!"OPEN".equals(before.get("status"))) throw conflict("This backorder has already closed.");
        var order = db.find(ORDER,scope,number(before,"order_id"));
        orders.editable(scope,order);
        var line = line(orders.lines(scope,number(order,"id")),number(before,"line_id"));
        var after = closeBackorder(scope,before,"REOPENED");
        orders.lineState(scope,line,"OPEN","REOPEN_BACKORDER",number(before,"reason_code_id"),input.notes().strip());
        var updated = touch(scope,order,"OPEN","REOPEN_BACKORDER",number(before,"reason_code_id"),input.notes().strip());
        data.event(scope,"updated",updated,v("backorder_id",id,"action","BACKORDER_REOPENED"));
        return present(after);
    }

    @Transactional
    public Map<String,Object> exception(long tenant,long warehouse,long orderId,String version,ExceptionInput input) {
        var scope = data.lock(tenant,warehouse,MODIFY);
        var order = current(scope,orderId,version);
        var result = db.insert(EXCEPTIONS,scope,v("order_id",orderId,"diagnostic_code","OPERATOR_REVIEW","severity",input.severity(),
                "detail",input.notes().strip(),"status","OPEN","actor_id",db.actor(),"correlation_id",db.correlation()));
        data.change(scope,"OPEN","outbound_exception",null,result);
        var updated = touch(scope,order,(String)order.get("status"),"OPEN_EXCEPTION",null,input.notes().strip());
        data.event(scope,"updated",updated,v("exception_id",result.get("id"),"action","EXCEPTION_OPENED"));
        return present(result);
    }

    @Transactional
    public Map<String,Object> resolve(long tenant,long warehouse,long id,String version,Notes input) {
        var scope = data.lock(tenant,warehouse,MODIFY);
        var before = db.find(EXCEPTIONS,scope,id);
        match(version,number(before,"version"));
        if (!"OPEN".equals(before.get("status"))) throw conflict("This exception is already resolved.");
        var order = db.find(ORDER,scope,number(before,"order_id"));
        var after = db.revise(EXCEPTIONS,scope,before,v("status","RESOLVED","resolved_by",db.actor(),"resolved_at",now(),"resolution",input.notes().strip()));
        data.change(scope,"RESOLVE","outbound_exception",before,after);
        var updated = touch(scope,order,(String)order.get("status"),"RESOLVE_EXCEPTION",null,input.notes().strip());
        data.event(scope,"updated",updated,v("exception_id",id,"action","EXCEPTION_RESOLVED"));
        return present(after);
    }

    private Map<String,Object> current(Scope scope,long id,String version) {
        var order = db.find(ORDER,scope,id);
        match(version,number(order,"version"));
        orders.editable(scope,order);
        return order;
    }

    private void noHold(Scope scope,long id) {
        if (db.count("""
                SELECT count(*) FROM outbound.order_hold WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND order_id=:id AND released_at IS NULL
                """,scope,v("id",id))>0) throw conflict("Release active holds before changing demand.");
    }

    private Map<String,Object> touch(Scope scope,Map<String,Object> order,String status,String action,Long reason,String notes) {
        var after = db.revise(ORDER,scope,order,v("updated_at",now(),"status",status));
        data.history(scope,number(order,"id"),null,order.get("status"),status,action,reason,notes);
        data.change(scope,action,"outbound_order",order,after);
        return after;
    }

    private static Map<String,Object> line(List<Map<String,Object>> lines,long id) {
        return lines.stream().filter(row -> number(row,"id")==id).findFirst()
                .orElseThrow(() -> invalid("Choose a line from the selected order."));
    }

    private void fulfill(Scope scope,Map<String,Object> line,String column,BigDecimal amount) {
        var before = db.find(FULFILLMENT,scope,number(line,"fulfillment_id"));
        var after = db.revise(FULFILLMENT,scope,before,v(column,decimal(line,column).add(amount),"updated_at",now()));
        data.change(scope,"UPDATE","outbound_fulfillment",before,after);
    }

    private boolean remaining(Scope scope,long orderId) {
        return orders.lines(scope,orderId).stream().anyMatch(line -> decimal(line,"remaining_quantity").signum()>0);
    }

    private void requireWholeSerialUnits(Scope scope,Map<String,Object> line,BigDecimal quantity) {
        if (quantity.stripTrailingZeros().scale()>0 && db.count("""
                SELECT count(*) FROM master.item_master WHERE tenant_id=:tenant_id AND id=:item AND serial_controlled
                """,scope,v("item",line.get("item_id")))>0) throw invalid("Serial-controlled demand requires whole base units.");
    }

    private Map<String,Object> openBackorder(Scope scope,long lineId) {
        return db.optional("""
                SELECT * FROM outbound.order_backorder WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND line_id=:line AND status='OPEN'
                """,scope,v("line",lineId));
    }

    private Map<String,Object> closeBackorder(Scope scope,Map<String,Object> before,String status) {
        var after = db.revise(BACKORDERS,scope,before,v("status",status,"closed_at",now(),"closed_by",db.actor()));
        data.change(scope,status,"outbound_backorder",before,after);
        return after;
    }

    private OutboundValidation.HeaderData copySnapshot(Scope scope,long order) {
        var address = db.one("""
                SELECT master_address_id AS id,master_version AS version,destination_code AS code,name,line1,line2,city,region,postal_code,
                       country_code,order_version FROM outbound.order_address
                 WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND order_id=:order ORDER BY order_version DESC LIMIT 1
                """,scope,v("order",order),"Destination snapshot");
        var route = db.optional("""
                SELECT route_id AS id,master_version AS version,route_code AS code,origin_address_id,destination_address_id,carrier_id
                  FROM outbound.order_route WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND order_id=:order AND order_version=:version
                """,scope,v("order",order,"version",address.get("order_version")));
        return new OutboundValidation.HeaderData(Map.of(),address,route);
    }

    private static Object sqlValue(Object value) {
        return value instanceof java.sql.Date date ? date.toLocalDate() : value;
    }

    static LocalDate date(Object value) {
        return (LocalDate)sqlValue(value);
    }
}
