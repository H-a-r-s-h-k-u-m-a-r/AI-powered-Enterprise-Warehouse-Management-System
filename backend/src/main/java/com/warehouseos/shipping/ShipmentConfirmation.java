package com.warehouseos.shipping;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inventory.InventoryLedger;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.shipping.ShippingData.*;

@Service
@Profile("local")
class ShipmentConfirmation {
    private final ShippingData data;
    private final ShippingPlanning planning;
    private final ShippingVerification verification;
    private final InventoryLedger ledger;

    record Command(@NotNull @AssertTrue Boolean confirmed) {}
    record CartonWork(Map<String,Object> carton, Map<String,Object> assignment,
                      List<Map<String,Object>> contents, List<Map<String,Object>> lines) {}

    ShipmentConfirmation(ShippingData data,ShippingPlanning planning,ShippingVerification verification,InventoryLedger ledger) {
        this.data=data;this.planning=planning;this.verification=verification;this.ledger=ledger;
    }

    @Transactional
    public JsonNode confirm(long tenant,long warehouse,long id,String expected,String key,Command input) {
        var scope=data.lock(tenant,warehouse,CONFIRM);
        return data.db.replay(scope,"SHIP_CONFIRM",key,v("shipment",id,"confirmed",input.confirmed()),() -> execute(scope,id,expected,key));
    }

    private Map<String,Object> execute(Scope scope,long id,String expected,String key) {
        var shipment=data.current(SHIPMENT,scope,id,expected);
        status(shipment,"PLANNED");
        var policy=data.policy(scope);
        data.checkSchedule(policy,shipment);
        var load=data.db.one("""
                SELECT l.* FROM loading.load_header l JOIN loading.load_shipment s ON s.load_id=l.id AND s.active
                WHERE s.tenant_id=:tenant_id AND s.warehouse_id=:warehouse_id AND s.shipment_id=:id
                """,scope,v("id",id),"Assigned load");
        long loadId=number(load,"id");
        var closure=verification.requireClosure(scope,load);
        if (policy.requireSeal() && closure.get("seal_id")==null || number(load,"policy_revision")!=policy.revision()) {
            throw conflict("The current seal and shipping policy are required.");
        }
        if (verification.hasOpenException(scope,loadId,id)) throw conflict("Resolve shipping exceptions before deducting stock.");
        var dock=data.dock(scope,load);
        long at=number(dock.appointment(),"dock_location_id");
        var lines=planning.lines(scope,id);
        planning.validateDemand(scope,lines,enabled(shipment,"allow_partial") && policy.allowPartial());
        var work=validateCartons(scope,id,loadId,at,dock,policy,lines);
        var proof=data.add("shipping.confirmation",scope,v("shipment_id",id,"load_id",loadId,
                "closure_id",closure.get("id"),"request_key",key));
        long proofId=number(proof,"id");
        var priorCounters=new LinkedHashMap<Long,Map<String,Object>>();
        var adapterLines=new ArrayList<Map<String,Object>>();
        var orders=new TreeSet<Long>();
        var waves=new TreeSet<Long>();
        for (var carton:work) {
            for (var line:carton.lines()) {
                long lineId=number(line,"line_id");
                var posted=ledger.shipOutbound(scope,number(line,"balance_id"),at,number(carton.carton(),"lpn_id"),decimal(line,"quantity"),proofId);
                data.add("shipping.confirmation_line",scope,v("confirmation_id",proofId,"shipment_line_id",line.get("id"),
                        "ledger_transaction_id",posted.get("id"),"quantity",line.get("quantity")));
                data.event(scope,"inventory.shipped","inventory_transaction",posted);
                priorCounters.computeIfAbsent(lineId, ignored -> fulfillment(scope,lineId));
                orders.add(number(line,"order_id"));
                waves.add(number(line,"wave_id"));
                adapterLines.add(present(v("line_id",lineId,"order_id",line.get("order_id"),"carton_id",carton.carton().get("id"),
                        "wave_id",line.get("wave_id"),"quantity",line.get("quantity"),"unit",baseUnit(scope,lineId),
                        "inventory_transaction_id",posted.get("id"))));
            }
        }
        data.db.count("SELECT shipping.apply_confirmation(:tenant_id,:warehouse_id,:proof)::bigint",scope,v("proof",proofId));
        for (var entry:priorCounters.entrySet()) {
            var after=fulfillment(scope,entry.getKey());
            data.audit(scope,"SHIP","outbound_fulfillment",entry.getValue(),after);
            completeLine(scope,entry.getKey(),after);
        }
        for (var carton:work) {
            var box=data.db.revise(CARTON,scope,carton.carton(),v("status","SHIPPED"));
            var assigned=data.db.revise(ASSIGNMENT,scope,carton.assignment(),v("status","SHIPPED"));
            data.audit(scope,"SHIP","carton",carton.carton(),box);
            data.audit(scope,"SHIP","load_assignment",carton.assignment(),assigned);
            data.add("packing.carton_history",scope,v("carton_id",box.get("id"),"action","SHIP","status","SHIPPED"));
        }
        var after=data.db.revise(SHIPMENT,scope,shipment,v("status","CONFIRMED"));
        data.history(scope,after,"CONFIRM",null);
        data.audit(scope,"CONFIRM","shipment",shipment,after);
        data.audit(scope,"CONFIRM","shipment_confirmation",null,proof);
        for (long order:orders) completeOrder(scope,order);
        for (long wave:waves) completeCommitments(scope,wave);

        var event=present(after);
        event.put("confirmation_id",Long.toString(proofId));
        event.put("load_id",Long.toString(loadId));
        event.put("closure_id",Long.toString(number(closure,"id")));
        event.put("confirmed_at",present(proof).get("created_at"));
        event.put("lines",adapterLines);
        data.event(scope,"shipment.confirmed","shipment",id,event);
        return event;
    }

    private List<CartonWork> validateCartons(Scope scope,long ship,long load,long dockLocation,Dock dock,Policy policy,List<Map<String,Object>> lines) {
        var work=new ArrayList<CartonWork>();
        for (var membership:planning.members(scope,ship)) {
            long member=number(membership,"id"), box=number(membership,"carton_id");
            var carton=data.db.find(CARTON,scope,box);
            status(carton,"LOADED");
            if (!idMatches(carton,"location_id",dockLocation)) throw conflict("The loaded carton is outside the assigned dock.");
            var assignment=data.db.one("""
                    SELECT a.* FROM loading.assignment a WHERE a.tenant_id=:tenant_id AND a.warehouse_id=:warehouse_id
                      AND a.load_id=:load AND a.shipment_id=:shipment AND a.membership_id=:member AND a.carton_id=:carton AND a.status='LOADED'
                      AND EXISTS (SELECT 1 FROM loading.scan s WHERE s.assignment_id=a.id AND s.accepted AND s.action='LOAD')
                    """,scope,v("load",load,"shipment",ship,"member",member,"carton",box),"Confirmed loading assignment");
            var contents=data.contents(scope,box);
            var expected=lines.stream().filter(line->number(line,"membership_id")==member).toList();
            data.stock(scope,carton,contents);
            planning.equipment(carton,contents,dock);
            if (expected.size()!=contents.size() || expected.stream().anyMatch(line->contents.stream().noneMatch(content->
                    number(content,"id")==number(line,"content_id") && idMatches(content,"balance_id",number(line,"balance_id"))
                    && decimal(content,"quantity").compareTo(decimal(line,"quantity"))==0))) {
                throw conflict("The loaded carton contents changed after shipment planning.");
            }
            for (var content:contents) verifyLot(policy,content);
            work.add(new CartonWork(carton,assignment,contents,expected));
        }
        if (work.isEmpty()) throw conflict("Confirm at least one loaded carton.");
        return work;
    }

    private void verifyLot(Policy policy,Map<String,Object> content) {
        var today=LocalDate.now(policy.timeZone());
        long shelf=number(content,"min_shelf_life_days");
        var expiration=content.get("expiration_date");
        if (content.get("required_lot")!=null && !Objects.equals(content.get("required_lot"),content.get("lot_code"))
                || expiration==null && shelf>0
                || expiration!=null && (!date(expiration).isAfter(today) || date(expiration).isBefore(today.plusDays(shelf)))) {
            throw conflict("The lot no longer meets shipment shelf-life and identity requirements.");
        }
    }

    private String baseUnit(Scope scope,long line) {
        return (String)data.db.find("outbound.outbound_order_line",scope,line).get("base_uom");
    }

    private Map<String,Object> fulfillment(Scope scope,long line) {
        return data.db.one("""
                SELECT * FROM outbound.order_fulfillment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND line_id=:id
                """,scope,v("id",line),"Order fulfillment");
    }

    private void completeLine(Scope scope,long line,Map<String,Object> fulfillment) {
        if (decimal(fulfillment,"shipped_quantity").signum()<=0 || outstanding(fulfillment).signum()!=0) return;
        var before=data.db.find("outbound.outbound_order_line",scope,line);
        var after=data.db.revise("outbound.outbound_order_line",scope,before,v("status","SHIPPED"));
        data.audit(scope,"SHIP","outbound_line",before,after);
        data.add("outbound.order_status_history",scope,v("order_id",before.get("order_id"),"line_id",line,
                "previous_status",before.get("status"),"status","SHIPPED","action","SHIP"));
    }

    private void completeOrder(Scope scope,long order) {
        var before=data.db.find("outbound.outbound_order",scope,order);
        var remaining=data.db.rows("""
                SELECT * FROM outbound.order_fulfillment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND order_id=:id
                """,scope,v("id",order)).stream().map(ShipmentConfirmation::outstanding).reduce(BigDecimal.ZERO,BigDecimal::add);
        boolean full=remaining.signum()==0;
        var after=data.db.revise("outbound.outbound_order",scope,before,v("status",full?"SHIPPED":"OPEN","updated_at",now()));
        data.audit(scope,full?"SHIP":"PARTIAL_SHIP","outbound_order",before,after);
        data.add("outbound.order_status_history",scope,v("order_id",order,"previous_status",before.get("status"),"status",after.get("status"),
                "action",full?"SHIP":"PARTIAL_SHIP"));
        var view=present(after);
        view.put("outstanding_quantity",remaining.stripTrailingZeros().toPlainString());
        data.event(scope,full?"order.shipped":"order.partially.shipped","outbound_order",order,view);
    }

    private void completeCommitments(Scope scope,long wave) {
        var closeable=data.db.rows("""
                SELECT k.* FROM wave.order_commitment k WHERE k.tenant_id=:tenant_id AND k.warehouse_id=:warehouse_id
                  AND k.wave_id=:wave AND k.active AND NOT EXISTS (
                       SELECT 1 FROM picking.effective_allocation a JOIN inventory.reservation r ON r.id=a.reservation_id
                       WHERE a.wave_id=k.wave_id AND a.order_id=k.order_id AND a.active AND (
                           r.status='ACTIVE' OR a.committed_quantity>COALESCE((
                                SELECT sum(ch.quantity) FROM shipping.confirmation_line ch JOIN shipping.shipment_line sl ON sl.id=ch.shipment_line_id
                                WHERE sl.allocation_id=a.id),0)))
                ORDER BY k.order_id
                """,scope,v("wave",wave));
        for (var open:closeable) {
            var request=data.db.find("outbound.order_release_request",scope,number(open,"release_request_id"));
            var done=data.db.revise("outbound.order_release_request",scope,request,v("status","COMPLETED"));
            var inactive=data.db.one("""
                    UPDATE wave.order_commitment SET active=false WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                       AND id=:id AND active RETURNING *
                    """,scope,v("id",open.get("id")),"Active order commitment");
            data.audit(scope,"COMPLETE","order_release_request",request,done);
            data.audit(scope,"COMPLETE","wave_order_commitment",open,inactive);
        }
        if (data.db.count("""
                SELECT count(*) FROM wave.order_commitment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND wave_id=:id AND active
                """,scope,v("id",wave))!=0) return;
        var header=data.db.find("wave.wave_header",scope,wave);
        status(header,"RELEASED");
        var release=data.db.one("""
                SELECT * FROM wave.wave_release WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND wave_id=:wave AND status='RELEASED'
                """,scope,v("wave",wave),"Active wave release");
        var finished=data.db.revise("wave.wave_release",scope,release,v("status","COMPLETED"));
        var after=data.db.revise("wave.wave_header",scope,header,v("status","COMPLETED","updated_at",now()));
        data.add("wave.wave_history",scope,v("wave_id",wave,"action","SHIP_COMPLETE","previous_status","RELEASED",
                "status","COMPLETED","wave_version",after.get("version")));
        data.audit(scope,"COMPLETE","wave_release",release,finished);
        data.audit(scope,"COMPLETE","wave",header,after);
        data.event(scope,"wave.completed","wave",after);
    }

    @Transactional
    public void failed(long tenant,long warehouse,long id,String expected,String key,String reason) {
        if (key==null || !key.matches("[A-Za-z0-9._:-]{1,120}") || expected==null) return;
        var scope=data.lock(tenant,warehouse,CONFIRM);
        var shipment=data.db.find(SHIPMENT,scope,id);
        long version=number(shipment,"version");
        if (!"PLANNED".equals(shipment.get("status")) || !("\""+version+"\"").equals(expected)) return;
        data.db.replay(scope,"SHIP_CONFIRM_FAILURE",key,v("shipment",id),() -> {
            var failure=data.add("shipping.confirmation_failure",scope,v("shipment_id",id,"shipment_version",version,
                    "request_key",key,"reason",reason.substring(0,Math.min(500,reason.length()))));
            data.audit(scope,"REJECT","shipment_confirmation_attempt",null,failure);
            data.event(scope,"shipment.confirmation.failed","shipment",id,present(failure));
            return failure;
        });
    }

    private static BigDecimal outstanding(Map<String,Object> f) {
        return decimal(f,"ordered_quantity").subtract(decimal(f,"cancelled_quantity")).subtract(decimal(f,"split_quantity"))
                .subtract(decimal(f,"shipped_quantity"));
    }
}
