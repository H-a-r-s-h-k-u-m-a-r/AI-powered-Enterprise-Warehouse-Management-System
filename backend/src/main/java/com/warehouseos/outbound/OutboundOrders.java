package com.warehouseos.outbound;

import java.util.List;
import java.util.Map;

import jakarta.validation.Validator;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.outbound.OutboundData.*;

@Service
@Profile("local")
class OutboundOrders {
    record Intake(Map<String,Object> order, boolean duplicate) {}
    private final OpsDatabase db;
    private final OutboundData data;
    private final OutboundValidation rules;
    private final Validator validator;
    private final OutboundPolicy policy;

    OutboundOrders(OpsDatabase db, OutboundData data, OutboundValidation rules, Validator validator, OutboundPolicy policy) {
        this.db = db;
        this.data = data;
        this.rules = rules;
        this.validator = validator;
        this.policy = policy;
    }

    @Transactional
    public JsonNode create(long tenant,long warehouse,String source,String key,OutboundOrderInput input) {
        var scope = data.lock(tenant,warehouse,"MANUAL".equals(source) ? CREATE : IMPORT);
        return db.replay(scope,"OUTBOUND_ORDER_"+source,key,input,() -> {
            var intake = intake(scope,source,input);
            var result = present(intake.order());
            result.remove("source_fingerprint");
            result.put("duplicate",intake.duplicate());
            return result;
        });
    }

    Intake intake(Scope scope,String source,OutboundOrderInput input) {
        validateInput(input);
        String external = text(input.externalReference());
        boolean manual = "MANUAL".equals(source);
        if (manual && external!=null) throw invalid("External references belong to external intake.");
        if (!manual && external==null) throw invalid("Supply the source's stable external order reference.");
        String digest = manual ? null : db.fingerprint(input);
        if (!manual) {
            var existing = db.optional("""
                    SELECT * FROM outbound.outbound_order WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                      AND source_system=:source AND external_reference=:ref
                    """,scope,v("source",source,"ref",external));
            if (existing!=null) {
                if (!digest.equals(existing.get("source_fingerprint"))) throw conflict("External order reference already identifies a different payload.");
                return new Intake(existing,true);
            }
        }
        String orderCode = code(input.code());
        if (orderCode==null && !manual) orderCode = source+"-"+db.fingerprint(external).substring(0,24).toUpperCase(java.util.Locale.ROOT);
        if (orderCode==null || !orderCode.matches("[A-Z0-9][A-Z0-9._-]{0,79}")) throw invalid("Supply a valid order code.");
        if (db.count("""
                SELECT count(*) FROM outbound.outbound_order WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND code=:code
                """,scope,v("code",orderCode))>0) throw conflict("The order code is already in use in this warehouse.");

        var header = rules.header(scope,input.header());
        var lines = rules.lines(scope,input.lines());
        var fields = header.fields();
        fields.putAll(v("code",orderCode,"source_system",source,"external_reference",external,"source_fingerprint",digest));
        var order = insert(scope,fields,lines,header, "DRAFT");
        if (!manual) data.event(scope,"imported",order,Map.of());
        return new Intake(order,false);
    }

    private void validateInput(OutboundOrderInput input) {
        var violations = validator.validate(input);
        if (!violations.isEmpty()) {
            var violation = violations.stream().min(java.util.Comparator.comparing(row -> row.getPropertyPath().toString())).orElseThrow();
            throw invalid(violation.getPropertyPath()+" "+violation.getMessage()+".");
        }
    }

    Map<String,Object> insert(Scope scope,Map<String,Object> fields,List<Map<String,Object>> lines,
            OutboundValidation.HeaderData header,String status) {
        fields.putAll(v("status",status,"validated_at","OPEN".equals(status) ? now() : null,
                "actor_id",db.actor(),"correlation_id",db.correlation()));
        var order = db.insert(ORDER,scope,fields);
        long id = number(order,"id");
        snapshots(scope,order,header);
        for (var line : lines) insertLine(scope,id,line,status);
        data.history(scope,id,null,null,status,"CREATE",null,null);
        data.change(scope,"CREATE","outbound_order",null,order);
        data.event(scope,"created",order,v("line_count",lines.size()));
        return order;
    }

    Map<String,Object> insertLine(Scope scope,long order,Map<String,Object> fields,String status) {
        fields.putAll(v("order_id",order,"status",status,"actor_id",db.actor(),"correlation_id",db.correlation()));
        var row = db.insert(LINE,scope,fields);
        long id = number(row,"id");
        db.insert(FULFILLMENT,scope,v("order_id",order,"line_id",id,"ordered_quantity",row.get("ordered_quantity")));
        data.history(scope,order,id,null,status,"CREATE",null,null);
        data.change(scope,"CREATE","outbound_order_line",null,row);
        return row;
    }

    void snapshots(Scope scope,Map<String,Object> order,OutboundValidation.HeaderData header) {
        long id = number(order,"id");
        var address = header.address();
        var saved = db.insert("outbound.order_address",scope,v("order_id",id,"order_version",order.get("version"),
                "master_address_id",address.get("id"),"master_version",address.get("version"),"destination_code",address.get("code"),
                "name",address.get("name"),"line1",address.get("line1"),"line2",address.get("line2"),"city",address.get("city"),
                "region",address.get("region"),"postal_code",address.get("postal_code"),"country_code",address.get("country_code"),
                "actor_id",db.actor(),"correlation_id",db.correlation()));
        data.change(scope,"SNAPSHOT","outbound_address",null,saved);
        var route = header.route();
        if (route!=null) {
            var attached = db.insert("outbound.order_route",scope,v("order_id",id,"order_version",order.get("version"),
                    "route_id",route.get("id"),"master_version",route.get("version"),"route_code",route.get("code"),
                    "origin_address_id",route.get("origin_address_id"),"destination_address_id",route.get("destination_address_id"),
                    "carrier_id",route.get("carrier_id"),"actor_id",db.actor(),"correlation_id",db.correlation()));
            data.change(scope,"SNAPSHOT","outbound_route",null,attached);
        }
    }

    static String source(String value) {
        String system = code(value);
        if (system==null || !List.of("RMS","OMS","ERP").contains(system)) throw invalid("Choose an external source system: RMS, OMS or ERP.");
        return system;
    }

    @Transactional
    public Map<String,Object> amend(long tenant,long warehouse,long id,String version,OutboundOrderInput.Header input) {
        var scope = data.lock(tenant,warehouse,MODIFY);
        var before = db.find(ORDER,scope,id);
        match(version,number(before,"version"));
        editable(scope,before);
        var header = rules.header(scope,input);
        var fields = header.fields();
        if (!before.get("order_type").equals(fields.remove("order_type"))) throw invalid("An accepted order keeps its original type.");
        fields.put("updated_at",now());
        var after = db.revise(ORDER,scope,before,fields);
        snapshots(scope,after,header);
        data.history(scope,id,null,before.get("status"),after.get("status"),"AMEND",null,null);
        data.change(scope,"AMEND","outbound_order",before,after);
        data.event(scope,"updated",after,Map.of());
        return present(after);
    }

    @Transactional
    public Map<String,Object> validate(long tenant,long warehouse,long id,String version) {
        var scope = data.lock(tenant,warehouse,MODIFY);
        var before = db.find(ORDER,scope,id);
        match(version,number(before,"version"));
        if (!"DRAFT".equals(before.get("status"))) throw conflict("Only a draft order can be validated.");
        editable(scope,before);
        for (var line : lines(scope,id)) {
            if (!"DRAFT".equals(line.get("status"))) continue;
            var item = rules.item(scope,(String)line.get("item_code"));
            if (!item.get("base_uom").equals(line.get("base_uom"))) throw conflict("An accepted line's base UOM has changed. Review its demand.");
            rules.conversion(scope,number(line,"item_id"),(String)line.get("requested_uom"),(String)line.get("base_uom"));
            lineState(scope,line,"OPEN","VALIDATE",null,null);
        }
        verifyPartner(scope,before,"customer_id","master.customer_master","customer");
        verifyPartner(scope,before,"store_id","master.store_master","store");
        verifyPartner(scope,before,"supplier_id","master.supplier_master","supplier");
        verifyPartner(scope,before,"destination_address_id","master.address_master","delivery address");
        var route = id(before,"route_id");
        if (route!=null) {
            var active = rules.byId(scope,"master.route_master",route,"route");
            if (!active.get("destination_address_id").equals(before.get("destination_address_id"))) {
                throw invalid("The route no longer matches the accepted destination.");
            }
        }
        else if (Boolean.TRUE.equals(policy.current(scope).get("require_route"))) throw invalid("The warehouse now requires a route.");
        var after = db.revise(ORDER,scope,before,v("status","OPEN","validated_at",now(),"updated_at",now()));
        data.history(scope,id,null,before.get("status"),"OPEN","VALIDATE",null,null);
        data.change(scope,"VALIDATE","outbound_order",before,after);
        data.event(scope,"validated",after,Map.of());
        return present(after);
    }

    private void verifyPartner(Scope scope,Map<String,Object> order,String field,String table,String label) {
        Long id = id(order,field);
        if (id!=null) rules.byId(scope,table,id,label);
    }

    void editable(Scope scope,Map<String,Object> order) {
        if (!List.of("DRAFT","OPEN").contains(order.get("status"))) throw conflict("This order no longer accepts changes.");
        long id = number(order,"id");
        if (db.count("""
                SELECT count(*) FROM outbound.order_fulfillment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND order_id=:id AND planned_quantity+allocated_quantity>shipped_quantity
                """,scope,v("id",id))>0
                || db.count("""
                SELECT count(*) FROM outbound.order_release_request WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND order_id=:id AND status IN ('REQUESTED','RELEASED')
                """,scope,v("id",id))>0) throw conflict("Resolve downstream commitments before changing this order.");
    }

    List<Map<String,Object>> lines(Scope scope,long order) {
        return db.rows("""
                SELECT l.*,f.id AS fulfillment_id,f.version AS fulfillment_version,f.planned_quantity,f.allocated_quantity,
                     f.picked_quantity,f.packed_quantity,f.shipped_quantity,f.cancelled_quantity,f.split_quantity,
                     COALESCE(b.quantity,0) AS backordered_quantity,
                     f.ordered_quantity-f.cancelled_quantity-f.split_quantity-f.allocated_quantity-f.planned_quantity AS remaining_quantity
                  FROM outbound.outbound_order_line l JOIN outbound.order_fulfillment f ON f.line_id=l.id
                  LEFT JOIN outbound.order_backorder b ON b.line_id=l.id AND b.status='OPEN'
                 WHERE l.tenant_id=:tenant_id AND l.warehouse_id=:warehouse_id AND l.order_id=:id ORDER BY l.id
                """,scope,v("id",order));
    }

    Map<String,Object> lineState(Scope scope,Map<String,Object> line,String state,String action,Long reason,String notes) {
        var after = db.revise(LINE,scope,line,v("status",state));
        data.history(scope,number(line,"order_id"),number(line,"id"),line.get("status"),state,action,reason,notes);
        data.change(scope,action,"outbound_order_line",line,after);
        return after;
    }
}
