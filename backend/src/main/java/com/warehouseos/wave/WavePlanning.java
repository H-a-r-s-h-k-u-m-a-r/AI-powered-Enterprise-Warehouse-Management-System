package com.warehouseos.wave;

import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.warehouseos.iam.Scope;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.wave.WaveData.*;

@Service
@Profile("local")
public class WavePlanning {
    private final WaveData data;
    private final AllocationPreview preview;

    WavePlanning(WaveData data,AllocationPreview preview) { this.data=data; this.preview=preview; }

    @Transactional
    public Map<String,Object> plan(long tenant,long warehouse,long id,String expected) {
        var scope=data.locked(tenant,warehouse,PLAN);
        var wave=data.current(scope,id,expected);
        if (!List.of("DRAFT","PLANNED","PLAN_FAILED","RELEASE_FAILED").contains(wave.get("status"))) throw conflict("This wave cannot be planned.");
        var pending=data.change(scope,wave,"START_PLAN",v("status","PLANNING"));
        AllocationPreview.Preview calculated;
        try { calculated=preview.calculate(scope,pending); }
        catch (ResponseStatusException rejected) {
            failure(scope,id,"PLAN_INPUT_INVALID",rejected.getReason());
            return present(data.change(scope,pending,"PLAN_FAILED",v("status","PLAN_FAILED","active_plan_id",null)));
        }
        long version=data.db.count("""
                SELECT COALESCE(max(plan_version),0)+1 FROM wave.wave_plan
                 WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND wave_id=:id
                """,scope,v("id",id));
        var current=calculated.input();
        var plan=data.add("wave.wave_plan",scope,v("wave_id",id,"plan_version",version,
                "strategy_id",pending.get("strategy_id"),"policy_id",pending.get("policy_id"),"template_id",pending.get("template_id"),
                "outbound_policy_revision",current.context().revision(),"planning_date",current.context().today(),
                "plan_digest",calculated.digest(),"status",calculated.shortage().signum()>0?"SHORT":"READY",
                "planned_quantity",calculated.planned(),"shortage_quantity",calculated.shortage(),
                "weight_g",current.workload().weight(),"volume_mm3",current.workload().volume()));
        for (var line : calculated.lines()) persist(scope,pending,plan,line,current.config().policy());
        boolean release=calculated.releasable();
        if (!release) failure(scope,id,"NO_RELEASABLE_PLAN","Review blocked demand and shortages before planning again.");
        var after=data.change(scope,pending,release?"PLAN":"PLAN_FAILED",
                v("status",release?"PLANNED":"PLAN_FAILED","active_plan_id",plan.get("id")));
        data.db.audit("CREATE","wave_plan",scope,null,plan);
        data.emit(scope,version==1?"wave.planned":"wave.replanned",after,v("plan_id",plan.get("id"),"plan_version",version,
                "planned_quantity",calculated.planned(),"shortage_quantity",calculated.shortage(),"releasable",release));
        var result=present(after);
        result.put("plan_version",Long.toString(version));
        result.put("planned_quantity",calculated.planned().stripTrailingZeros().toPlainString());
        result.put("shortage_quantity",calculated.shortage().stripTrailingZeros().toPlainString());
        return result;
    }

    private void persist(Scope scope,Map<String,Object> wave,Map<String,Object> plan,AllocationPreview.Line line,Map<String,Object> policy) {
        long id=number(wave,"id"), planId=number(plan,"id");
        var source=line.demand();
        var detail=data.add("wave.plan_detail",scope,v("wave_id",id,"plan_id",planId,"demand_id",source.get("wave_demand_id"),
                "order_id",source.get("order_id"),"line_id",source.get("id"),"item_id",source.get("item_id"),"base_uom",source.get("base_uom"),
                "order_version",source.get("order_version"),"line_version",source.get("version"),"fulfillment_version",source.get("fulfillment_version"),
                "quantity",source.get("demand_quantity"),"planned_quantity",line.planned()));
        var request=data.add("wave.allocation_request",scope,v("wave_id",id,"plan_id",planId,
                "detail_id",detail.get("id"),"requested_quantity",detail.get("quantity")));
        for (var candidate : line.candidates()) {
            var stock=candidate.position();
            data.add("wave.allocation_candidate",scope,v("wave_id",id,"plan_id",planId,"request_id",request.get("id"),
                    "balance_id",stock.get("id"),"balance_version",stock.get("version"),"location_id",stock.get("location_id"),
                    "lpn_id",stock.get("lpn_id"),"lot_id",stock.get("lot_id"),"rank",candidate.rank(),"observed_available",candidate.observed(),
                    "selected_quantity",candidate.allocated(),"picking_method",candidate.method(),"decision_code",candidate.decision()));
        }
        if (line.shortfall().signum()==0) return;
        var shortage=data.add("wave.shortage",scope,v("wave_id",id,"plan_id",planId,"detail_id",detail.get("id"),
                "quantity",line.shortfall(),"shortage_code",line.issue(),"disposition",policy.get("shortage_action")));
        data.db.audit("DETECT","allocation_shortage",scope,null,shortage);
        data.emit(scope,"allocation.shortage.detected",wave,v("plan_id",planId,"shortage_id",shortage.get("id"),"line_id",source.get("id"),
                "quantity",line.shortfall(),"diagnostic_code",line.issue()));
        if (line.reserveCoverage().signum()>0) {
            var replenishment=data.add("wave.replenishment_requirement",scope,v("wave_id",id,"plan_id",planId,
                    "shortage_id",shortage.get("id"),"reserve_quantity",line.reserveCoverage(),"status","REQUIRED"));
            data.db.audit("REQUIRE","replenishment_requirement",scope,null,replenishment);
            data.emit(scope,"replenishment.required",wave,v("plan_id",planId,"requirement_id",replenishment.get("id"),
                    "shortage_id",shortage.get("id"),"reserve_quantity",line.reserveCoverage()));
        }
    }

    void failure(Scope scope,long wave,String code,String detail) {
        String description=detail==null?"Review the wave and try again.":detail;
        var exception=data.add("wave.wave_exception",scope,v("wave_id",wave,"diagnostic_code",code,
                "detail",description.length()>500?description.substring(0,500):description));
        data.db.audit("DETECT","wave_exception",scope,null,exception);
    }
}
