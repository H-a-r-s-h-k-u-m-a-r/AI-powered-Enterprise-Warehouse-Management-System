package com.warehouseos.shipping;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import com.warehouseos.iam.Scope;
import com.warehouseos.foundation.CatalogNotFound;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.shipping.ShippingData.*;

@Service
@Profile("local")
public class ShippingPlanning {
    private final ShippingData data;

    public record PolicyWrite(@NotNull Boolean allowPartial,@NotNull Boolean requireSeal,@NotNull Boolean requireManifest) {}
    record Shipment(@NotBlank @Size(max=80) String code,@NotNull @Positive Long carrierId,
                    @NotEmpty @Size(max=100) List<@NotNull @Positive Long> cartonIds,
                    @NotNull OffsetDateTime startsAt,@NotNull OffsetDateTime endsAt,
                    @NotNull Boolean allowPartial,@Min(1) @Max(999) Integer priority) {}
    record Rule(@Size(max=60) String route,@NotBlank @Size(max=60) String destination,
                @NotBlank @Size(max=24) String serviceLevel,@NotNull @Min(1) @Max(100) Integer maxShipments) {}
    record Load(@NotBlank @Size(max=80) String code,@NotNull @Positive Long appointmentId,
                @Size(max=100) List<@NotNull @Positive Long> shipmentIds,@Valid Rule rule) {}
    record Assign(@NotEmpty @Size(max=100) List<@NotNull @Positive Long> shipmentIds) {}
    record Reason(@NotBlank @Size(max=500) String reason) {}

    ShippingPlanning(ShippingData data) { this.data=data; }

    @Transactional
    public Map<String,Object> policy(long tenant,long warehouse,String expected,PolicyWrite input) {
        var scope=data.lock(tenant,warehouse,CONFIGURE);
        var before=data.db.optional("SELECT * FROM shipping.policy WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id ORDER BY revision DESC LIMIT 1",
                scope,Map.of());
        long revision=before==null?0:number(before,"revision");
        match(expected,revision);
        ActiveLoadPolicyGuard.check(data.db,scope);
        var after=data.add("shipping.policy",scope,v("revision",revision+1,"allow_partial",input.allowPartial(),
                "require_seal",input.requireSeal(),"require_manifest",input.requireManifest()));
        data.audit(scope,"PUBLISH","shipping_policy",before,after);
        return present(after);
    }

    @Transactional
    public JsonNode shipment(long tenant,long warehouse,String key,Shipment input) {
        var scope=data.lock(tenant,warehouse,PLAN);
        return data.db.replay(scope,"SHIPMENT_PLAN",key,input,() -> createShipment(scope,input));
    }

    private Map<String,Object> createShipment(Scope scope,Shipment input) {
        data.activeCarrier(scope,input.carrierId());
        var policy=data.policy(scope);
        if (input.allowPartial() && !policy.allowPartial()) throw conflict("Shipping and outbound policy must both permit partial shipment.");
        if (!input.startsAt().isBefore(input.endsAt()) || !input.endsAt().isAfter(now())) throw invalid("Set a valid future-ending shipment window.");
        unique(input.cartonIds());
        var cartons=new LinkedHashMap<Map<String,Object>,List<Map<String,Object>>>();
        var orders=new LinkedHashMap<Long,Map<String,Object>>();
        for (long id : input.cartonIds()) {
            var carton=data.db.find(CARTON,scope,id);
            status(carton,"STAGED");
            if (data.db.count("""
                    SELECT count(*) FROM shipping.shipment_carton WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                       AND carton_id=:id AND active
                    """,scope,v("id",id))>0) throw conflict("A selected carton already belongs to an active shipment.");
            var contents=data.contents(scope,id);
            data.stock(scope,carton,contents);
            cartons.put(carton,contents);
            orders.computeIfAbsent(number(carton,"order_id"),order -> order(scope,order));
        }
        var first=orders.values().iterator().next();
        String route=(String)first.get("route_code"), destination=(String)first.get("destination_code");
        String service=(String)first.get("service_level");
        if (destination==null || policy.forceRoute() && route==null) throw conflict("A destination and any required route must be recorded.");
        LocalDate requested=date(first.get("requested_ship_date")),late=date(first.get("late_ship_date"));
        long priority=999;
        for (var order : orders.values()) {
            if (!Objects.equals(destination,order.get("destination_code")) || !Objects.equals(route,order.get("route_code"))
                    || !Objects.equals(service,order.get("service_level")) || !Objects.equals(first.get("master_address_id"),order.get("master_address_id"))) {
                throw conflict("Consolidate only orders with the same accepted destination, route and service level.");
            }
            if (order.get("route_carrier_id")!=null && !idMatches(order,"route_carrier_id",input.carrierId())) {
                throw conflict("Use the carrier recorded in the accepted route.");
            }
            if (date(order.get("requested_ship_date")).isAfter(requested)) requested=date(order.get("requested_ship_date"));
            if (date(order.get("late_ship_date")).isBefore(late)) late=date(order.get("late_ship_date"));
            priority=Math.min(priority,number(order,"priority_rank"));
        }
        if (input.startsAt().atZoneSameInstant(policy.timeZone()).toLocalDate().isBefore(requested)
                || input.endsAt().minusNanos(1000).atZoneSameInstant(policy.timeZone()).toLocalDate().isAfter(late)) {
            throw conflict("The shipment window must fit the orders’ warehouse-local requested and late ship dates.");
        }
        validateDemand(scope,cartons.values().stream().flatMap(List::stream).toList(),input.allowPartial());
        var shipment=data.add(SHIPMENT,scope,v("code",code(input.code()),"carrier_id",input.carrierId(),"route_code",route,
                "destination_code",destination,"service_level",service,"priority",input.priority()==null?priority:input.priority(),
                "starts_at",input.startsAt(),"ends_at",input.endsAt(),"requested_ship_date",requested,"late_ship_date",late,
                "allow_partial",input.allowPartial(),"policy_revision",policy.revision(),"outbound_revision",policy.outboundRevision()));
        long shipmentId=number(shipment,"id");
        for (var entry : cartons.entrySet()) {
            var member=data.add(MEMBERSHIP,scope,v("shipment_id",shipmentId,"carton_id",entry.getKey().get("id")));
            data.audit(scope,"ASSIGN","shipment_carton",null,member);
            for (var content : entry.getValue()) data.add("shipping.shipment_line",scope,v("shipment_id",shipmentId,
                    "membership_id",member.get("id"),"content_id",content.get("id"),"order_id",content.get("order_id"),
                    "line_id",content.get("line_id"),"wave_id",content.get("wave_id"),"allocation_id",content.get("allocation_id"),
                    "balance_id",content.get("balance_id"),"quantity",content.get("quantity")));
        }
        data.history(scope,shipment,"PLAN",null);
        data.audit(scope,"CREATE","shipment",null,shipment);
        data.event(scope,"shipment.created","shipment",shipment);
        return shipment;
    }

    @Transactional
    public Map<String,Object> cancelShipment(long tenant,long warehouse,long id,String expected,Reason input) {
        var scope=data.lock(tenant,warehouse,PLAN);
        var before=data.current(SHIPMENT,scope,id,expected);
        status(before,"PLANNED");
        if (data.db.count("""
                SELECT count(*) FROM loading.load_shipment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND shipment_id=:id AND active
                """,scope,v("id",id))>0) throw conflict("Remove the load assignment before cancelling the shipment.");
        for (var row : members(scope,id)) retire(scope,row);
        var after=data.db.revise(SHIPMENT,scope,before,v("status","CANCELLED"));
        data.history(scope,after,"CANCEL",input.reason().strip());
        data.audit(scope,"CANCEL","shipment",before,after);
        return present(after);
    }

    @Transactional
    public JsonNode createLoad(long tenant,long warehouse,String key,Load input) {
        var scope=data.lock(tenant,warehouse,LOAD_PLAN);
        return data.db.replay(scope,"LOAD_CREATE",key,input,() -> {
            boolean manual=input.shipmentIds()!=null && !input.shipmentIds().isEmpty();
            if (manual==(input.rule()!=null)) throw invalid("Choose explicit shipments or a load selection rule.");
            if (manual) unique(input.shipmentIds());
            var appointment=data.db.find(APPOINTMENT,scope,input.appointmentId());
            if (!"OUTBOUND".equals(appointment.get("direction"))) throw invalid("Use an outbound appointment.");
            var visit=data.db.find(VISIT,scope,number(appointment,"outbound_visit_id"));
            var trailer=data.db.find(TRAILER,scope,number(visit,"trailer_id"));
            long carrier=number(trailer,"carrier_id");
            var eligible=manual?input.shipmentIds().stream().map(id -> data.db.find(SHIPMENT,scope,id)).toList()
                    :ruleCandidates(scope,carrier,input.rule());
            if (eligible.isEmpty()) throw conflict("No shipment matches these load planning rules.");
            var first=eligible.getFirst();
            var load=data.add(LOAD,scope,v("code",code(input.code()),"appointment_id",input.appointmentId(),"visit_id",visit.get("id"),
                    "carrier_id",carrier,"route_code",first.get("route_code"),"destination_code",first.get("destination_code"),
                    "service_level",first.get("service_level"),"policy_revision",data.policy(scope).revision()));
            var dock=data.dock(scope,load);
            int added=0;
            for (var shipment : eligible) {
                List<Map<String,Object>> items;
                try {
                    items=assignable(scope,load,dock,shipment);
                } catch (ResponseStatusException | CatalogNotFound rejected) {
                    if (manual) throw rejected;
                    continue;
                }
                reserve(scope,load,shipment,items);
                added++;
            }
            if (added==0) throw conflict("No shipment can be assigned within the trailer and dock constraints.");
            data.audit(scope,"CREATE","load",null,load);
            data.event(scope,"load.created","load",load);
            data.event(scope,"trailer.assigned","load",load);
            return load;
        });
    }

    @Transactional
    public JsonNode assign(long tenant,long warehouse,long id,String expected,String key,Assign input) {
        var scope=data.lock(tenant,warehouse,LOAD_PLAN);
        return data.db.replay(scope,"LOAD_ASSIGN",key,v("load",id,"shipments",input.shipmentIds()),() -> {
            var load=data.current(LOAD,scope,id,expected);
            status(load,"OPEN");
            var dock=data.dock(scope,load);
            unique(input.shipmentIds());
            for (long ship : input.shipmentIds()) {
                var shipment=data.db.find(SHIPMENT,scope,ship);
                reserve(scope,load,shipment,assignable(scope,load,dock,shipment));
            }
            return reviseLoad(scope,load,"ASSIGN");
        });
    }

    List<Map<String,Object>> members(Scope scope,long shipment) {
        return data.db.rows("""
                SELECT * FROM shipping.shipment_carton WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND shipment_id=:id AND active ORDER BY id
                """,scope,v("id",shipment));
    }

    List<Map<String,Object>> lines(Scope scope,long shipment) {
        return data.db.rows("""
                SELECT sl.* FROM shipping.shipment_line sl JOIN shipping.shipment_carton sc ON sc.id=sl.membership_id AND sc.active
                WHERE sl.tenant_id=:tenant_id AND sl.warehouse_id=:warehouse_id AND sl.shipment_id=:id ORDER BY sl.id
                """,scope,v("id",shipment));
    }

    void validateDemand(Scope scope,List<Map<String,Object>> lines,boolean partial) {
        if (lines.isEmpty()) throw conflict("At least one staged carton is required.");
        var byLine=new HashMap<Long,BigDecimal>();
        var byOrder=new HashMap<Long,BigDecimal>();
        for (var line : lines) {
            byLine.merge(number(line,"line_id"),decimal(line,"quantity"),BigDecimal::add);
            byOrder.merge(number(line,"order_id"),decimal(line,"quantity"),BigDecimal::add);
        }
        for (var entry : byLine.entrySet()) {
            var f=data.db.one("""
                    SELECT * FROM outbound.order_fulfillment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND line_id=:id
                    """,scope,v("id",entry.getKey()),"Fulfillment line");
            if (entry.getValue().compareTo(decimal(f,"packed_quantity").subtract(decimal(f,"shipped_quantity")))>0) {
                throw conflict("Shipment quantities exceed confirmed, unshipped packing.");
            }
        }
        for (var entry : byOrder.entrySet()) {
            order(scope,entry.getKey());
            var remaining=decimal(data.db.one("""
                    SELECT COALESCE(sum(ordered_quantity-cancelled_quantity-split_quantity-shipped_quantity),0) AS quantity
                    FROM outbound.order_fulfillment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND order_id=:id
                    """,scope,v("id",entry.getKey()),"Outstanding order quantity"),"quantity");
            if (entry.getValue().compareTo(remaining)>0 || !partial && entry.getValue().compareTo(remaining)!=0) {
                throw conflict("Select the complete outstanding order or authorize partial shipment under the current policies.");
            }
        }
    }

    Map<String,Object> order(Scope scope,long order) {
        var row=data.db.one("""
                SELECT o.*,p.rank AS priority_rank,a.master_address_id,a.destination_code,r.route_code,r.carrier_id AS route_carrier_id
                FROM outbound.outbound_order o JOIN outbound.order_priority p ON p.code=o.priority
                LEFT JOIN LATERAL (SELECT * FROM outbound.order_address x WHERE x.order_id=o.id ORDER BY order_version DESC LIMIT 1) a ON true
                LEFT JOIN outbound.order_route r ON r.order_id=o.id AND r.order_version=a.order_version
                WHERE o.tenant_id=:tenant_id AND o.warehouse_id=:warehouse_id AND o.id=:id
                """,scope,v("id",order),"Outbound order");
        status(row,"OPEN");
        if ("TRANSFER".equals(row.get("order_type"))) throw conflict("Cross-warehouse transfer accounting is deferred.");
        if (data.db.count("""
                SELECT count(*) FROM outbound.order_hold WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND order_id=:id AND released_at IS NULL
                """,scope,v("id",order))>0) throw conflict("An active order hold prevents shipping.");
        if (data.db.count("""
                SELECT count(*) FROM outbound.order_exception WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND order_id=:id AND status='OPEN' AND severity='BLOCK'
                """,scope,v("id",order))>0) throw conflict("A blocking outbound order exception prevents shipping.");
        return row;
    }

    Map<String,Object> reviseLoad(Scope scope,Map<String,Object> load,String action) {
        var after=data.db.revise(LOAD,scope,load,v("status",load.get("status")));
        data.audit(scope,action,"load",load,after);
        return after;
    }

    Map<String,Object> retire(Scope scope,Map<String,Object> member) {
        var row=data.db.one("""
                UPDATE shipping.shipment_carton SET active=false WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND id=:id AND active RETURNING *
                """,scope,v("id",member.get("id")),"Active shipment carton");
        data.audit(scope,"REMOVE","shipment_carton",member,row);
        return row;
    }

    void equipment(Map<String,Object> carton,List<Map<String,Object>> contents,Dock dock) {
        var trailer=dock.trailer();
        var length=decimal(carton,"measured_length_mm");
        var width=decimal(carton,"measured_width_mm");
        boolean floor=(length.compareTo(decimal(trailer,"length_mm"))<=0 && width.compareTo(decimal(trailer,"width_mm"))<=0)
                || (length.compareTo(decimal(trailer,"width_mm"))<=0 && width.compareTo(decimal(trailer,"length_mm"))<=0);
        if (!floor || decimal(carton,"measured_height_mm").compareTo(decimal(trailer,"height_mm"))>0) throw conflict("The carton dimensions exceed the trailer envelope.");
        for (var row : contents) {
            if (enabled(row,"hazmat") && !enabled(trailer,"hazmat_allowed")) throw conflict("The trailer does not permit hazardous cargo.");
            if ("PALLET".equals(row.get("packaging")) && !enabled(trailer,"pallet_allowed")) throw conflict("The trailer does not accept palletized cargo.");
            if (enabled(row,"temperature_controlled")) {
                var min=decimal(row,"temperature_min");var max=decimal(row,"temperature_max");var setpoint=decimal(dock.visit(),"temperature_c");
                if (!"REEFER".equals(trailer.get("equipment")) || min==null || max==null || setpoint==null
                        || setpoint.compareTo(min)<0 || setpoint.compareTo(max)>0) throw conflict("The recorded reefer temperature does not meet the item limits.");
            }
        }
    }

    List<Map<String,Object>> assignments(Scope scope,long load) {
        return data.db.rows("""
                SELECT * FROM loading.assignment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND load_id=:load AND status<>'REMOVED' ORDER BY id
                """,scope,v("load",load));
    }

    void capacity(Map<String,Object> trailer,List<Map<String,Object>> lines) {
        BigDecimal weight=BigDecimal.ZERO, volume=BigDecimal.ZERO;
        for (var assignment : lines) {
            weight=weight.add(decimal(assignment,"weight_g"));
            volume=volume.add(decimal(assignment,"volume_mm3"));
        }
        if (weight.compareTo(decimal(trailer,"max_weight_g"))>0 || volume.compareTo(decimal(trailer,"max_volume_mm3"))>0) {
            throw conflict("Trailer weight or volume capacity is exceeded.");
        }
    }

    private List<Map<String,Object>> assignable(Scope scope,Map<String,Object> load,Dock dock,Map<String,Object> shipment) {
        status(shipment,"PLANNED");
        long ship=number(shipment,"id");
        var policy=data.policy(scope);
        if (number(shipment,"policy_revision")!=policy.revision() || number(shipment,"outbound_revision")!=policy.outboundRevision()) {
            throw conflict("Shipping policy changed. Replan the shipment.");
        }
        if (number(load,"carrier_id")!=number(shipment,"carrier_id") || !Objects.equals(load.get("route_code"),shipment.get("route_code"))
                || !Objects.equals(load.get("destination_code"),shipment.get("destination_code"))
                || !Objects.equals(load.get("service_level"),shipment.get("service_level"))) {
            throw conflict("The shipment carrier, route, destination and service level must match the load.");
        }
        if (!instant(shipment.get("starts_at")).isBefore(instant(dock.appointment().get("ends_at")))
                || !instant(shipment.get("ends_at")).isAfter(instant(dock.appointment().get("starts_at")))) {
            throw conflict("The shipping and dock windows do not overlap.");
        }
        if (data.db.count("""
                SELECT count(*) FROM loading.load_shipment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND shipment_id=:id AND active
                """,scope,v("id",ship))>0) throw conflict("This shipment already belongs to a load.");
        var membership=members(scope,ship);
        if (membership.isEmpty()) throw conflict("The shipment has no active cartons.");
        var batch=new ArrayList<Map<String,Object>>();
        for (var member : membership) {
            var carton=data.db.find(CARTON,scope,number(member,"carton_id"));
            status(carton,"STAGED");
            var contents=data.contents(scope,number(carton,"id"));
            data.stock(scope,carton,contents);
            equipment(carton,contents,dock);
            BigDecimal quantity=contents.stream().map(row->decimal(row,"quantity")).reduce(BigDecimal.ZERO,BigDecimal::add);
            batch.add(v("load_id",load.get("id"),"shipment_id",ship,"membership_id",member.get("id"),"carton_id",carton.get("id"),
                    "staging_location_id",carton.get("location_id"),"weight_g",carton.get("measured_weight_g"),"volume_mm3",volume(carton),"quantity",quantity));
        }
        var totals=new ArrayList<>(assignments(scope,number(load,"id")));
        totals.addAll(batch);
        capacity(dock.trailer(),totals);
        return batch;
    }

    private void reserve(Scope scope,Map<String,Object> load,Map<String,Object> shipment,List<Map<String,Object>> batch) {
        var link=data.add("loading.load_shipment",scope,v("load_id",load.get("id"),"shipment_id",shipment.get("id")));
        data.audit(scope,"ASSIGN","load_shipment",null,link);
        for (var fields : batch) {
            var work=data.db.insert("task.work_task",scope,v("task_type","LOAD","status","READY",
                    "priority",shipment.get("priority"),"actor_id",data.db.actor()));
            fields.put("task_id",work.get("id"));
            var row=data.add(ASSIGNMENT,scope,fields);
            data.audit(scope,"CREATE","work_task",null,work);
            data.audit(scope,"RESERVE","load_assignment",null,row);
            data.event(scope,"load.assigned","load_assignment",row);
        }
    }

    private List<Map<String,Object>> ruleCandidates(Scope scope,long carrier,Rule rule) {
        return data.db.rows("""
                SELECT * FROM shipping.shipment s WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND carrier_id=:carrier
                  AND route_code IS NOT DISTINCT FROM CAST(:route AS varchar) AND destination_code=:destination AND service_level=:service
                  AND ends_at>statement_timestamp() AND status='PLANNED'
                  AND NOT EXISTS (SELECT 1 FROM loading.load_shipment l WHERE l.shipment_id=s.id AND l.active)
                ORDER BY priority,ends_at,id LIMIT :limit
                """,scope,v("carrier",carrier,"route",rule.route()==null?null:code(rule.route()),"destination",code(rule.destination()),
                "service",code(rule.serviceLevel()),"limit",rule.maxShipments()));
    }

    private static void unique(List<Long> ids) {
        if (new HashSet<>(ids).size()!=ids.size()) throw invalid("Select each record once.");
    }
}
