package com.warehouseos.shipping;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import com.warehouseos.iam.Scope;
import com.warehouseos.inventory.InventoryLedger;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.shipping.ShippingData.*;

@Service
@Profile("local")
class ShippingLoading {
    private final ShippingData data;
    private final ShippingPlanning planning;
    private final InventoryLedger ledger;

    record Scan(@NotBlank @Size(max=80) String trailer,@NotBlank @Size(max=80) String dock,
                @NotBlank @Size(max=80) String carton,@Size(max=500) String reason) {}
    record ShortShipment(@NotNull @Positive Long assignmentId,@NotBlank @Size(max=500) String reason) {}

    static final class ScanConflict extends ResponseStatusException {
        final String code;
        ScanConflict(HttpStatus status,String code,String detail) { super(status,detail);this.code=code; }
    }

    ShippingLoading(ShippingData data,ShippingPlanning planning,InventoryLedger ledger) {
        this.data=data; this.planning=planning; this.ledger=ledger;
    }

    @Transactional
    public JsonNode scan(long tenant,long warehouse,long id,String expected,String key,Scan input,boolean unload) {
        var scope=data.lock(tenant,warehouse,unload?UNLOAD:RF_LOAD);
        return data.db.replay(scope,unload?"SHIP_RF_UNLOAD":"SHIP_RF_LOAD",key,v("load",id,"scan",input),() -> {
            var load=data.current(LOAD,scope,id,expected);
            status(load,"OPEN");
            var dock=data.dock(scope,load);
            long location=number(dock.appointment(),"dock_location_id");
            if (!code(input.trailer()).equals(dock.trailer().get("code"))) {
                throw new ScanConflict(HttpStatus.BAD_REQUEST,"INCORRECT_TRAILER","Scan the assigned trailer.");
            }
            if (!code(input.dock()).equals(locationCode(scope,location))) {
                throw new ScanConflict(HttpStatus.BAD_REQUEST,"INCORRECT_DOCK","Scan the dock assigned to this trailer.");
            }
            String scanned=code(input.carton());
            var matches=data.db.rows("""
                    SELECT a.* FROM loading.assignment a JOIN shipping.shipment_carton m ON m.id=a.membership_id AND m.active
                    JOIN packing.carton c ON c.id=a.carton_id JOIN inventory.inventory_lpn l ON l.id=c.lpn_id
                    WHERE a.tenant_id=:tenant_id AND a.warehouse_id=:warehouse_id AND a.load_id=:load AND a.status<>'REMOVED'
                      AND (l.code=:code OR 'C-'||c.id=:code)
                    ORDER BY a.id LIMIT 2
                    """,scope,v("load",id,"code",scanned));
            if (matches.isEmpty()) throw new ScanConflict(HttpStatus.BAD_REQUEST,"UNEXPECTED_CARTON","The scanned carton is outside this load.");
            if (matches.size()!=1) {
                throw new ScanConflict(HttpStatus.CONFLICT,"AMBIGUOUS_CARTON","The identifier matches multiple cartons. Verify the scanned label.");
            }
            var assignment=matches.getFirst();
            Object state=assignment.get("status");
            if (unload?!"LOADED".equals(state):!List.of("ASSIGNED","UNLOADED").contains(state)) {
                throw new ScanConflict(HttpStatus.CONFLICT,"DUPLICATE_SCAN","This carton is already in that scan state.");
            }
            var shipment=data.db.find(SHIPMENT,scope,number(assignment,"shipment_id"));
            status(shipment,"PLANNED");
            var policy=data.policy(scope);
            if (!unload) data.checkSchedule(policy,shipment);
            var carton=data.db.find(CARTON,scope,number(assignment,"carton_id"));
            status(carton,unload?"LOADED":"STAGED");
            long staging=number(assignment,"staging_location_id");
            if (number(carton,"location_id")!=(unload?location:staging)) throw conflict("The carton left its assigned source location.");
            var contents=data.contents(scope,number(carton,"id"));
            data.stock(scope,carton,contents);
            if (unload) {
                if (input.reason()==null || input.reason().isBlank()) throw invalid("Record the controlled unloading reason.");
                stageCapacity(scope,staging,decimal(assignment,"quantity"),contents,shipment);
            } else {
                planning.capacity(dock.trailer(),planning.assignments(scope,id));
                planning.equipment(carton,contents,dock);
                planning.order(scope,number(carton,"order_id"));
            }
            long assignmentId=number(assignment,"id"), destination=unload?staging:location;
            for (var line : contents) ledger.moveForLoad(scope,number(line,"balance_id"),destination,assignmentId,unload);
            var changedCarton=data.db.revise(CARTON,scope,carton,v("status",unload?"STAGED":"LOADED","location_id",destination));
            String action=unload?"UNLOAD":"LOAD";
            var after=data.db.revise(ASSIGNMENT,scope,assignment,v("status",unload?"UNLOADED":"LOADED"));
            data.taskTransition(scope,assignment,action,unload?"READY":"COMPLETED",unload?null:data.db.actor());
            var scan=record(scope,id,assignmentId,input,action,true,null);
            data.audit(scope,action,"carton",carton,changedCarton);
            data.audit(scope,action,"load_assignment",assignment,after);
            data.add("packing.carton_history",scope,v("carton_id",carton.get("id"),"action",action,
                    "status",changedCarton.get("status"),"notes",input.reason()));
            var revisedLoad=planning.reviseLoad(scope,load,action);
            var event=present(after);
            event.put("scan_id",present(scan).get("id"));
            event.put("load_version",present(revisedLoad).get("version"));
            data.event(scope,unload?"carton.unloaded":"carton.loaded","load_assignment",assignmentId,event);
            return event;
        });
    }

    @Transactional
    public JsonNode shortShipment(long tenant,long warehouse,long id,String expected,String key,ShortShipment input) {
        var scope=data.lock(tenant,warehouse,VERIFY);
        return data.db.replay(scope,"SHIP_SHORT",key,v("load",id,"short",input),() -> {
            var load=data.current(LOAD,scope,id,expected);
            status(load,"OPEN");
            var assignment=data.db.find(ASSIGNMENT,scope,input.assignmentId());
            if (!idMatches(assignment,"load_id",id) || !List.of("ASSIGNED","UNLOADED").contains(assignment.get("status"))) {
                throw conflict("Remove only an unshipped carton at staging. Unload it first if necessary.");
            }
            var shipment=data.db.find(SHIPMENT,scope,number(assignment,"shipment_id"));
            status(shipment,"PLANNED");
            if (!enabled(shipment,"allow_partial") || !data.policy(scope).allowPartial()) {
                throw conflict("Both the shipment and current warehouse policies must authorize short shipment.");
            }
            var carton=data.db.find(CARTON,scope,number(assignment,"carton_id"));
            status(carton,"STAGED");
            long ship=number(shipment,"id");
            if (planning.members(scope,ship).size()<2) throw conflict("At least one active carton must remain in the shipment.");
            var member=data.db.find(MEMBERSHIP,scope,number(assignment,"membership_id"));
            planning.retire(scope,member);
            var removed=data.db.revise(ASSIGNMENT,scope,assignment,v("status","REMOVED"));
            data.taskTransition(scope,assignment,"REMOVE","CANCELLED",null);
            var after=data.db.revise(SHIPMENT,scope,shipment,v("status","PLANNED"));
            data.history(scope,after,"SHORT_SHIPMENT",input.reason().strip());
            data.audit(scope,"SHORT_SHIPMENT","shipment",shipment,after);
            data.audit(scope,"REMOVE","load_assignment",assignment,removed);
            return planning.reviseLoad(scope,load,"SHORT_SHIPMENT");
        });
    }

    @Transactional
    public Map<String,Object> cancel(long tenant,long warehouse,long id,String expected,ShippingPlanning.Reason input) {
        var scope=data.lock(tenant,warehouse,LOAD_PLAN);
        var load=data.current(LOAD,scope,id,expected);
        status(load,"OPEN");
        for (var row : planning.assignments(scope,id)) {
            if (!List.of("ASSIGNED","UNLOADED").contains(row.get("status"))) throw conflict("Unload all physically loaded cartons before cancelling.");
            var removed=data.db.revise(ASSIGNMENT,scope,row,v("status","REMOVED"));
            data.taskTransition(scope,row,"REMOVE","CANCELLED",null);
            data.audit(scope,"REMOVE","load_assignment",row,removed);
        }
        var links=data.db.rows("""
                UPDATE loading.load_shipment SET active=false WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND load_id=:id AND active RETURNING *
                """,scope,v("id",id));
        for (var link : links) data.audit(scope,"CANCEL","load_shipment",null,link);
        var after=data.db.revise(LOAD,scope,load,v("status","CANCELLED"));
        for (var link : links) data.history(scope,data.db.find(SHIPMENT,scope,number(link,"shipment_id")),"LOAD_CANCELLED",input.reason().strip());
        data.audit(scope,"CANCEL","load",load,after);
        return present(after);
    }

    Map<String,Object> record(Scope scope,long load,Long assignment,Scan scan,String action,boolean accepted,String code) {
        var evidence=data.add("loading.scan",scope,v("load_id",load,"assignment_id",assignment,"action",action,
                "trailer",scan.trailer().strip(),"dock",scan.dock().strip(),"carton",scan.carton().strip(),"accepted",accepted,"diagnostic_code",code));
        data.audit(scope,accepted?"CONFIRM_SCAN":"REJECT_SCAN","loading_scan",null,evidence);
        return evidence;
    }

    private void stageCapacity(Scope scope,long id,BigDecimal moved,List<Map<String,Object>> contents,Map<String,Object> shipment) {
        var location=data.db.one("""
                SELECT * FROM task.execution_location WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND location_id=:id AND kind='STAGING' AND active
                """,scope,v("id",id),"Active staging location");
        if (location.get("route_code")!=null && !java.util.Objects.equals(location.get("route_code"),shipment.get("route_code"))
                || location.get("destination_code")!=null && !java.util.Objects.equals(location.get("destination_code"),shipment.get("destination_code"))
                || !enabled(location,"hazmat_allowed") && contents.stream().anyMatch(row->enabled(row,"hazmat"))) {
            throw conflict("The original staging location no longer permits this cargo.");
        }
        var sum=data.db.one("""
                SELECT (SELECT COALESCE(sum(b.quantity),0) FROM inventory.inventory_balance b WHERE b.tenant_id=:tenant_id
                         AND b.warehouse_id=:warehouse_id AND b.location_id=:id)
                      +(SELECT COALESCE(sum(s.quantity),0) FROM packing.staging_assignment s WHERE s.tenant_id=:tenant_id
                         AND s.warehouse_id=:warehouse_id AND s.destination_location_id=:id AND s.status='ASSIGNED') AS quantity
                """,scope,v("id",id),"Staging capacity");
        if (decimal(sum,"quantity").add(moved).compareTo(decimal(location,"capacity"))>0) throw conflict("The original staging location has insufficient capacity.");
    }

    String locationCode(Scope scope,long id) {
        return (String)data.db.one("SELECT code FROM facility.location_master WHERE warehouse_id=:warehouse_id AND id=:id",
                scope,v("id",id),"Dock location").get("code");
    }
}
