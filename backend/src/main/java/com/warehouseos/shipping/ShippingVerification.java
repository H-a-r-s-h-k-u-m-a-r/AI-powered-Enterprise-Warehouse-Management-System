package com.warehouseos.shipping;

import java.math.BigDecimal;
import java.util.*;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.iam.Scope;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.shipping.ShippingData.*;

@Service
@Profile("local")
class ShippingVerification {
    private static final String EXCEPTION="shipping.exception", VERIFICATION="loading.verification", CLOSURE="loading.closure";
    private final ShippingData data;
    private final ShippingPlanning planning;
    private final ShippingLoading loading;
    private final ShippingYard yard;

    record Close(@NotNull @Positive Long verificationId,@Size(max=80) String seal) {}
    record Report(@NotBlank @Pattern(regexp="MISSING_CARTON|UNEXPECTED_CARTON|INCORRECT_CARTON|INCORRECT_TRAILER|CAPACITY|INCOMPLETE_SHIPMENT|DAMAGED|CLOSURE_FAILURE|CONFIRMATION_FAILURE|DUPLICATE_CONFIRMATION|DISPATCH_FAILURE")
                  String code,@NotBlank @Size(max=500) String description,@Positive Long assignmentId) {}
    record Result(List<Map<String,Object>> findings,int expectedCartons,int loadedCartons,
                  BigDecimal expectedQuantity,BigDecimal loadedQuantity,String digest) {
        boolean passed() { return findings.stream().noneMatch(row->enabled(row,"blocking")); }
    }

    ShippingVerification(ShippingData data,ShippingPlanning planning,ShippingLoading loading,ShippingYard yard) {
        this.data=data; this.planning=planning; this.loading=loading; this.yard=yard;
    }

    @Transactional
    public Map<String,Object> verify(long tenant,long warehouse,long id,String expected) {
        var scope=data.lock(tenant,warehouse,VERIFY);
        var load=data.current(LOAD,scope,id,expected);
        status(load,"OPEN");
        var result=evaluate(scope,load);
        var evidence=data.add(VERIFICATION,scope,v("load_id",id,"load_version",load.get("version"),
                "policy_revision",data.policy(scope).revision(),"digest",result.digest(),"passed",result.passed(),
                "expected_cartons",result.expectedCartons(),"loaded_cartons",result.loadedCartons(),
                "expected_quantity",result.expectedQuantity(),"loaded_quantity",result.loadedQuantity()));
        for (var item:result.findings()) {
            var fields=new LinkedHashMap<>(item);
            fields.put("verification_id",evidence.get("id"));
            var finding=data.add("loading.verification_finding",scope,fields);
            if (enabled(finding,"blocking")) data.event(scope,"load.exception.detected","load_verification",number(evidence,"id"),
                    v("load_id",id,"verification_id",evidence.get("id"),"finding_id",finding.get("id"),"code",finding.get("code")));
        }
        data.audit(scope,"VERIFY","load_verification",null,evidence);
        data.event(scope,"load.verified","load_verification",evidence);
        return present(evidence);
    }

    Result evaluate(Scope scope,Map<String,Object> load) {
        long id=number(load,"id");
        var findings=new ArrayList<Map<String,Object>>();
        var assignments=planning.assignments(scope,id);
        var shipments=shipments(scope,id);
        int loaded=0;
        BigDecimal expectedUnits=BigDecimal.ZERO, loadedUnits=BigDecimal.ZERO;
        Dock dock=null;
        try { dock=data.dock(scope,load); }
        catch (ResponseStatusException | CatalogNotFound rejected) { findings.add(finding(null,"DOCK_UNAVAILABLE","The assigned trailer or dock is unavailable.",true)); }
        if (assignments.isEmpty()) findings.add(finding(null,"EMPTY_LOAD","Assign at least one carton.",true));
        var policy=data.policy(scope);
        if (number(load,"policy_revision")!=policy.revision()) findings.add(finding(null,"POLICY_CHANGED","The shipping policy changed after load planning.",true));
        if (dock!=null) {
            try { planning.capacity(dock.trailer(),assignments); }
            catch (ResponseStatusException rejected) { findings.add(finding(null,"CAPACITY","The current trailer capacity is exceeded.",true)); }
        }
        var assigned=new HashSet<Long>();
        for (var row:assignments) {
            long member=number(row,"membership_id"), cartonId=number(row,"carton_id"), item=number(row,"id");
            if (!assigned.add(member)) findings.add(finding(item,"DUPLICATE_CARTON","The carton appears more than once.",true));
            expectedUnits=expectedUnits.add(decimal(row,"quantity"));
            var carton=data.db.find(CARTON,scope,cartonId);
            var membership=data.db.find(MEMBERSHIP,scope,member);
            if (!enabled(membership,"active") || number(membership,"carton_id")!=cartonId) {
                findings.add(finding(item,"UNEXPECTED_CARTON","The scan assignment no longer matches shipment membership.",true));
            }
            if (!"LOADED".equals(row.get("status")) || !"LOADED".equals(carton.get("status"))) {
                findings.add(finding(item,"MISSING_CARTON","The assigned carton has no current loaded confirmation.",true));
                continue;
            }
            loaded++;
            loadedUnits=loadedUnits.add(decimal(row,"quantity"));
            if (dock!=null && !idMatches(carton,"location_id",number(dock.appointment(),"dock_location_id"))) {
                findings.add(finding(item,"INCORRECT_DOCK","Carton inventory is outside the assigned dock.",true));
            }
            if (!data.hasStage(scope,cartonId)) findings.add(finding(item,"MISSING_STAGE","The carton has no confirmed staging evidence.",true));
            var contents=data.contents(scope,cartonId);
            try {
                data.stock(scope,carton,contents);
                if (dock!=null) planning.equipment(carton,contents,dock);
            } catch (ResponseStatusException | CatalogNotFound rejected) {
                findings.add(finding(item,"INVALID_COMMITMENT","Inventory, equipment or order commitment no longer matches the carton.",true));
            }
            if (data.db.count("""
                    SELECT count(*) FROM loading.scan WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                       AND assignment_id=:id AND action='LOAD' AND accepted
                    """,scope,v("id",item))==0) findings.add(finding(item,"MISSING_LOADING_SCAN","The carton has no accepted RF load scan.",true));
        }
        for (var shipment:shipments) {
            long ship=number(shipment,"id");
            var members=planning.members(scope,ship);
            if (members.isEmpty() || members.stream().anyMatch(row->!assigned.contains(number(row,"id")))) {
                findings.add(finding(null,"INCOMPLETE_SHIPMENT","Shipment " + shipment.get("code") + " lacks active carton assignments.",true));
            }
            if (!Objects.equals(load.get("destination_code"),shipment.get("destination_code"))
                    || !Objects.equals(load.get("route_code"),shipment.get("route_code"))
                    || !Objects.equals(load.get("service_level"),shipment.get("service_level"))
                    || number(load,"carrier_id")!=number(shipment,"carrier_id")) {
                findings.add(finding(null,"INCORRECT_DESTINATION","Shipment " + shipment.get("code") + " no longer matches this load.",true));
            }
            try {
                status(shipment,"PLANNED");
                data.checkSchedule(policy,shipment);
                planning.validateDemand(scope,planning.lines(scope,ship),enabled(shipment,"allow_partial"));
            } catch (ResponseStatusException | CatalogNotFound rejected) {
                findings.add(finding(null,"SHIPMENT_NOT_READY","Shipment " + shipment.get("code") + " violates its current schedule, policy or quantity rules.",true));
            }
        }
        if (hasOpenException(scope,id,null)) findings.add(finding(null,"OPEN_EXCEPTION","A mandatory shipping exception is unresolved.",true));
        for (var item:data.db.rows("""
                SELECT DISTINCT diagnostic_code FROM loading.scan
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND load_id=:id AND NOT accepted
                  AND diagnostic_code IS NOT NULL ORDER BY diagnostic_code
                """,scope,v("id",id))) {
            findings.add(finding(null,(String)item.get("diagnostic_code"),"Rejected RF attempt retained in scan history.",false));
        }
        String digest=data.db.fingerprint(v("assignments",assignments,"shipments",shipments,"findings",findings,
                "policy_revision",policy.revision(),"outbound_revision",policy.outboundRevision()));
        return new Result(findings,assignments.size(),loaded,expectedUnits,loadedUnits,digest);
    }

    @Transactional
    public JsonNode close(long tenant,long warehouse,long id,String expected,String key,Close input) {
        var scope=data.lock(tenant,warehouse,CLOSE);
        return data.db.replay(scope,"TRAILER_CLOSE",key,v("load",id,"close",input),() -> {
            var load=data.current(LOAD,scope,id,expected);
            status(load,"OPEN");
            var proof=data.db.find(VERIFICATION,scope,input.verificationId());
            var policy=data.policy(scope);
            var live=evaluate(scope,load);
            if (!idMatches(proof,"load_id",id) || number(proof,"load_version")!=number(load,"version")
                    || number(proof,"policy_revision")!=policy.revision() || !enabled(proof,"passed")
                    || !live.passed() || !live.digest().equals(proof.get("digest"))) {
                throw conflict("Run a passing verification for the current load and evidence.");
            }
            String seal=input.seal()==null || input.seal().isBlank()?null:code(input.seal());
            if (policy.requireSeal() && seal==null) throw invalid("Record the trailer seal required by shipping policy.");
            Map<String,Object> sealed=null;
            if (seal!=null) {
                sealed=data.add("yard.trailer_seal",scope,v("load_id",id,"visit_id",load.get("visit_id"),"code",seal));
                data.audit(scope,"SEAL","trailer_seal",null,sealed);
            }
            var after=data.db.revise(LOAD,scope,load,v("status","CLOSED"));
            var closure=data.add(CLOSURE,scope,v("load_id",id,"load_version",after.get("version"),
                    "verification_id",input.verificationId(),"seal_id",sealed==null?null:sealed.get("id")));
            data.audit(scope,"CLOSE","load",load,after);
            data.audit(scope,"CLOSE","trailer_closure",null,closure);
            yard.history(scope,number(load,"visit_id"),"CLOSE",number(load,"appointment_id"),null);
            for (var shipment:shipments(scope,id)) data.history(scope,shipment,"TRAILER_CLOSED",null);
            data.event(scope,"trailer.closed","load",id,v("load_id",id,"closure_id",closure.get("id"),
                    "visit_id",load.get("visit_id"),"seal",seal,"status","CLOSED"));
            return after;
        });
    }

    @Transactional
    public JsonNode reopen(long tenant,long warehouse,long id,String expected,String key,ShippingPlanning.Reason input) {
        var scope=data.lock(tenant,warehouse,REOPEN);
        return data.db.replay(scope,"TRAILER_REOPEN",key,v("load",id,"reason",input),() -> {
            var load=data.current(LOAD,scope,id,expected);
            var closure=requireClosure(scope,load);
            if (shipments(scope,id).stream().anyMatch(shipment->!"PLANNED".equals(shipment.get("status")))) {
                throw conflict("A trailer with a confirmed shipment cannot reopen.");
            }
            var reopening=data.add("loading.reopening",scope,v("closure_id",closure.get("id"),"reason",input.reason().strip()));
            var after=data.db.revise(LOAD,scope,load,v("status","OPEN"));
            data.audit(scope,"REOPEN","load",load,after);
            data.audit(scope,"REOPEN","trailer_reopening",null,reopening);
            yard.history(scope,number(load,"visit_id"),"REOPEN",number(load,"appointment_id"),input.reason().strip());
            for (var shipment:shipments(scope,id)) data.history(scope,shipment,"TRAILER_REOPENED",input.reason().strip());
            data.event(scope,"trailer.reopened","load",id,v("load_id",id,"closure_id",closure.get("id"),
                    "reopening_id",reopening.get("id"),"status","OPEN"));
            return after;
        });
    }

    Map<String,Object> requireClosure(Scope scope,Map<String,Object> load) {
        status(load,"CLOSED");
        data.dock(scope,load);
        return data.db.one("""
                SELECT c.* FROM loading.current_closure c JOIN loading.verification v ON v.id=c.verification_id
                LEFT JOIN yard.trailer_seal s ON s.id=c.seal_id
                WHERE c.tenant_id=:tenant_id AND c.warehouse_id=:warehouse_id AND c.load_id=:id AND c.load_version=:version
                   AND v.load_id=c.load_id AND v.passed AND v.load_version+1=c.load_version
                   AND (c.seal_id IS NULL OR (s.load_id=c.load_id AND s.visit_id=:visit))
                """,scope,v("id",load.get("id"),"version",load.get("version"),"visit",load.get("visit_id")),"Current trailer closure");
    }

    List<Map<String,Object>> shipments(Scope scope,long load) {
        return data.db.rows("""
                SELECT s.* FROM loading.load_shipment l JOIN shipping.shipment s ON s.id=l.shipment_id
                WHERE l.tenant_id=:tenant_id AND l.warehouse_id=:warehouse_id AND l.load_id=:id AND l.active ORDER BY s.id
                """,scope,v("id",load));
    }

    boolean hasOpenException(Scope scope,long load,Long shipment) {
        return data.db.count("""
                SELECT count(*) FROM shipping.exception e WHERE e.tenant_id=:tenant_id AND e.warehouse_id=:warehouse_id
                   AND e.status='OPEN' AND (e.load_id=:load OR e.shipment_id=CAST(:shipment AS bigint) OR EXISTS
                    (SELECT 1 FROM loading.load_shipment m WHERE m.load_id=:load AND m.shipment_id=e.shipment_id AND m.active))
                """,scope,v("load",load,"shipment",shipment))>0;
    }

    @Transactional
    public Map<String,Object> report(long tenant,long warehouse,long id,String expected,Report input) {
        var scope=data.lock(tenant,warehouse,RF_LOAD);
        var load=data.current(LOAD,scope,id,expected);
        if (!List.of("OPEN","CLOSED").contains(load.get("status"))) throw conflict("Report an exception on an active load.");
        Long shipment=null;
        if (input.assignmentId()!=null) {
            var assignment=data.db.find(ASSIGNMENT,scope,input.assignmentId());
            if (!idMatches(assignment,"load_id",id)) throw invalid("Choose a carton assignment on this load.");
            shipment=number(assignment,"shipment_id");
        }
        var evidence=data.add(EXCEPTION,scope,v("load_id",id,"shipment_id",shipment,"code",input.code(),"description",input.description().strip()));
        data.audit(scope,"REPORT","shipping_exception",null,evidence);
        data.event(scope,"load.exception.detected","shipping_exception",evidence);
        if ("OPEN".equals(load.get("status"))) planning.reviseLoad(scope,load,"REPORT_EXCEPTION");
        return present(evidence);
    }

    @Transactional
    public Map<String,Object> resolve(long tenant,long warehouse,long id,String expected,ShippingPlanning.Reason input) {
        var scope=data.lock(tenant,warehouse,VERIFY);
        var before=data.current(EXCEPTION,scope,id,expected);
        status(before,"OPEN");
        var after=data.db.revise(EXCEPTION,scope,before,v("status","RESOLVED","resolved_at",now(),"resolved_by",data.db.actor(),
                "resolution",input.reason().strip()));
        data.audit(scope,"RESOLVE","shipping_exception",before,after);
        if (before.get("load_id")!=null) {
            var load=data.db.find(LOAD,scope,number(before,"load_id"));
            if ("OPEN".equals(load.get("status"))) planning.reviseLoad(scope,load,"RESOLVE_EXCEPTION");
        }
        return present(after);
    }

    @Transactional
    public void rejectedScan(long tenant,long warehouse,long id,String key,ShippingLoading.Scan scan,boolean unload,String reason) {
        if (key==null || !key.matches("[A-Za-z0-9._:-]{1,120}")) return;
        var scope=data.lock(tenant,warehouse,unload?UNLOAD:RF_LOAD);
        var load=data.db.find(LOAD,scope,id);
        if (!"OPEN".equals(load.get("status"))) return;
        data.db.replay(scope,"REJECTED_LOAD_SCAN",key,v("load",id,"scan",scan,"reason",reason,"unload",unload),
                () -> loading.record(scope,id,null,scan,unload?"UNLOAD":"LOAD",false,reason));
    }

    private static Map<String,Object> finding(Long assignment,String code,String detail,boolean blocking) {
        return v("assignment_id",assignment,"code",code,"detail",detail,"blocking",blocking);
    }
}
