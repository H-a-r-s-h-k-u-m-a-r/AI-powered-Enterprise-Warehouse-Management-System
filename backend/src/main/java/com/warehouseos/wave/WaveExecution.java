package com.warehouseos.wave;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jakarta.validation.constraints.*;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.warehouseos.iam.Scope;
import com.warehouseos.inventory.InventoryReservations;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.wave.WaveData.*;

@Service
@Profile("local")
class WaveExecution {
    record Release(@NotNull @Positive Long planVersion,@NotNull @AssertTrue Boolean confirmed) {}
    record Notes(@NotBlank @Size(max=500) String notes) {}

    private static final String RELEASE_RECORD="wave.wave_release";
    private static final String ORDER="outbound.outbound_order";
    private static final String ORDER_RELEASE="outbound.order_release_request";
    private static final String BACKORDER="outbound.order_backorder";
    private static final String TASK="task.work_task";
    private final WaveData data;
    private final AllocationPreview allocation;
    private final InventoryReservations reservations;

    WaveExecution(WaveData data,AllocationPreview allocation,InventoryReservations reservations) {
        this.data=data;this.allocation=allocation;this.reservations=reservations;
    }

    @Transactional
    public JsonNode release(long tenant,long warehouse,long id,String expected,String key,Release request) {
        var scope=data.locked(tenant,warehouse,RELEASE);
        return data.db.replay(scope,"WAVE_RELEASE",key,v("wave",id,"plan_version",request.planVersion()),() -> {
            var wave=data.current(scope,id,expected);
            if (!"PLANNED".equals(wave.get("status")) || wave.get("active_plan_id")==null) throw conflict("Only a planned wave can be released.");
            var plan=data.db.find("wave.wave_plan",scope,number(wave,"active_plan_id"));
            if (number(plan,"plan_version")!=request.planVersion()) throw conflict("Select the current wave plan version.");
            if (data.db.count("""
                    SELECT count(*) FROM wave.release_attempt WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND request_key=:key
                    """,scope,v("key",key))>0) throw conflict("The release key already identifies an attempt. Replan and use a new key.");
            var preview=allocation.calculate(scope,wave);
            if (!preview.releasable() || !plan.get("plan_digest").equals(preview.digest())
                    || number(plan,"outbound_policy_revision")!=preview.input().context().revision()
                    || !date(plan.get("planning_date")).equals(preview.input().context().today())) {
                throw conflict("The wave plan is stale. Replan against current demand, stock and warehouse policy.");
            }
            return commit(scope,wave,plan,preview,key);
        });
    }

    private Map<String,Object> commit(Scope scope,Map<String,Object> wave,Map<String,Object> plan,AllocationPreview.Preview preview,String key) {
        long waveId=number(wave,"id"), planId=number(plan,"id");
        var policy=preview.input().config().policy();
        boolean backorder="BACKORDER".equals(policy.get("shortage_action"));
        var pending=data.change(scope,wave,"START_RELEASE",v("status","RELEASING"));
        var release=data.add(RELEASE_RECORD,scope,v("wave_id",waveId,"plan_id",planId,"status","RELEASED","request_key",key));
        long releaseId=number(release,"id");
        var orders=new LinkedHashMap<Long,Map<String,Object>>();
        var detail=details(scope,planId);
        for (var line : detail) {
            long order=number(line,"order_id");
            boolean planned=decimal(line,"planned_quantity").signum()>0;
            boolean deferred=backorder && decimal(line,"quantity").compareTo(decimal(line,"planned_quantity"))>0;
            if (planned || deferred) orders.computeIfAbsent(order,id -> commitOrder(scope,waveId,releaseId,id));
        }
        validateBackorderReason(scope,policy,detail);
        var expiry=now().plusMinutes(number(policy,"reservation_minutes"));
        int count=0;
        for (var line : detail) {
            long id=number(line,"line_id");
            BigDecimal quantity=decimal(line,"planned_quantity");
            if (quantity.signum()>0) {
                long demand=reservations.registerWaveDemand(scope,number(line,"item_id"),reference(waveId,id),quantity);
                for (var selected : picks(scope,planId,number(line,"id"))) {
                    createPick(scope,pending,planId,releaseId,line,selected,demand,expiry);
                    count++;
                }
            }
            if (backorder) backorder(scope,waveId,releaseId,line,policy,preview.input().context().today());
        }
        var previousFulfillment=fulfillment(scope,releaseId);
        applyCounters(scope,waveId,releaseId,false,orders,previousFulfillment);
        var after=data.change(scope,pending,"RELEASE",v("status","RELEASED"));
        var attempt=data.add("wave.release_attempt",scope,v("wave_id",waveId,"plan_version",plan.get("plan_version"),
                "request_key",key,"success",true,"release_id",releaseId));
        data.db.audit("RELEASE","wave_release",scope,null,release);
        data.db.audit("RELEASE","wave_release_attempt",scope,null,attempt);
        data.emit(scope,"wave.released",after,v("release_id",releaseId,"plan_id",planId,"plan_version",plan.get("plan_version"),
                "allocated_quantity",preview.planned(),"task_count",count,"expires_at",expiry.toString()));
        var result=present(after);
        result.put("release_id",Long.toString(releaseId));
        result.put("task_count",count);
        result.put("plan_version",plan.get("plan_version").toString());
        return result;
    }

    private Map<String,Object> commitOrder(Scope scope,long wave,long release,long id) {
        var before=data.db.find(ORDER,scope,id);
        var request=data.add(ORDER_RELEASE,scope,v("order_id",id,"planning_reference","WAVE:"+wave,"status","RELEASED"));
        var commitment=data.add("wave.order_commitment",scope,v("wave_id",wave,"release_id",release,
                "order_id",id,"release_request_id",request.get("id")));
        data.db.audit("COMMIT","order_release_request",scope,null,request);
        data.db.audit("COMMIT","wave_order_commitment",scope,null,commitment);
        return before;
    }

    private void createPick(Scope scope,Map<String,Object> wave,long plan,long release,Map<String,Object> line,Map<String,Object> candidate,
            long demand,OffsetDateTime expiry) {
        long waveId=number(wave,"id");
        var qty=decimal(candidate,"selected_quantity");
        var reserved=reservations.reserveWave(scope,demand,number(candidate,"balance_id"),qty,expiry);
        var committed=data.add("wave.allocation_result",scope,v("wave_id",waveId,"plan_id",plan,"release_id",release,
                "candidate_id",candidate.get("id"),"reservation_id",reserved.get("id"),"order_id",line.get("order_id"),
                "line_id",line.get("line_id"),"quantity",qty));
        var task=data.db.insert(TASK,scope,v("task_type","PICK","status","READY","priority",line.get("priority_rank"),"actor_id",data.db.actor()));
        var detail=data.add("wave.pick_detail",scope,v("wave_id",waveId,"allocation_id",committed.get("id"),"task_id",task.get("id"),
                "item_id",line.get("item_id"),"location_id",candidate.get("location_id"),"lpn_id",candidate.get("lpn_id"),"lot_id",candidate.get("lot_id"),
                "quantity",qty,"base_uom",line.get("base_uom"),"picking_method",candidate.get("picking_method"),"dependency_status","READY"));
        taskHistory(scope,task);
        data.db.audit("COMMIT","allocation_result",scope,null,committed);
        data.db.audit("CREATE","work_task",scope,null,task);
        data.db.audit("CREATE","wave_pick_detail",scope,null,detail);
        data.emit(scope,"allocation.committed",wave,v("release_id",release,"allocation_id",committed.get("id"),"order_id",line.get("order_id"),
                "line_id",line.get("line_id"),"reservation_id",reserved.get("id"),"quantity",qty));
        data.emit(scope,"pick.task.created",wave,v("task_id",task.get("id"),"allocation_id",committed.get("id"),
                "reservation_id",reserved.get("id"),"picking_method",candidate.get("picking_method"),"quantity",qty,"base_uom",line.get("base_uom")));
    }

    private void validateBackorderReason(Scope scope,Map<String,Object> policy,List<Map<String,Object>> details) {
        if (!"BACKORDER".equals(policy.get("shortage_action")) || details.stream().noneMatch(row -> decimal(row,"quantity")
                .compareTo(decimal(row,"planned_quantity"))>0)) return;
        if (data.db.count("""
                SELECT count(*) FROM master.reason_code WHERE tenant_id=:tenant_id AND id=:reason AND status='ACTIVE' AND transaction_type='OTHER'
                """,scope,v("reason",policy.get("backorder_reason_id")))!=1) throw conflict("The wave backorder reason is inactive.");
    }

    private void backorder(Scope scope,long wave,long release,Map<String,Object> line,Map<String,Object> policy,LocalDate today) {
        BigDecimal qty=decimal(line,"quantity").subtract(decimal(line,"planned_quantity"));
        if (qty.signum()==0) return;
        var record=data.add(BACKORDER,scope,v("order_id",line.get("order_id"),"line_id",line.get("line_id"),"quantity",qty,
                "status","OPEN","review_date",today.plusDays(1),"reason_code_id",policy.get("backorder_reason_id"),"notes","Wave shortage"));
        var link=data.add("wave.release_backorder",scope,v("wave_id",wave,"release_id",release,"backorder_id",record.get("id")));
        data.db.audit("BACKORDER","outbound_backorder",scope,null,record);
        data.db.audit("LINK","wave_release_backorder",scope,null,link);
        outboundBackorderEvent(scope,wave,release,line,record);
    }

    private void outboundBackorderEvent(Scope scope,long wave,long release,Map<String,Object> line,Map<String,Object> record) {
        long orderId=number(line,"order_id");
        var order=data.db.find(ORDER,scope,orderId);
        data.db.event("outbound.order.backordered","outbound_order",scope,orderId,v("schema_version",1,"order_id",orderId,
                "order_code",order.get("code"),"order_version",number(order,"version")+1,"status",order.get("status"),"source_system",order.get("source_system"),
                "external_reference",order.get("external_reference"),"backorder_id",record.get("id"),"line_id",line.get("line_id"),
                "quantity",record.get("quantity"),"reason_code_id",record.get("reason_code_id"),"wave_id",wave,"release_id",release));
    }

    @Transactional
    public JsonNode cancel(long tenant,long warehouse,long id,String version,String key,Notes input) {
        var scope=data.locked(tenant,warehouse,CANCEL);
        return data.db.replay(scope,"WAVE_CANCEL",key,v("wave",id,"notes",input.notes()),() -> {
            var wave=data.current(scope,id,version);
            if ("RELEASED".equals(wave.get("status"))) return present(reverse(scope,wave,input.notes().strip()));
            if (!List.of("DRAFT","PLANNED","PLAN_FAILED","HELD","RELEASE_FAILED").contains(wave.get("status"))) {
                throw conflict("This wave cannot be cancelled.");
            }
            return present(cancelled(scope,wave,input.notes().strip(),null));
        });
    }

    private Map<String,Object> reverse(Scope scope,Map<String,Object> wave,String notes) {
        long id=number(wave,"id");
        var policy=data.db.find(WaveSettings.POLICY,scope,number(wave,"policy_id"));
        if (!Boolean.TRUE.equals(policy.get("allow_released_cancel"))) throw conflict("The pinned release policy blocks released-wave cancellation.");
        var release=data.db.one("""
                SELECT * FROM wave.wave_release WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND wave_id=:wave AND status='RELEASED'
                """,scope,v("wave",id),"Wave release");
        long releaseId=number(release,"id");
        var pending=data.change(scope,wave,"START_CANCELLATION",v("status","CANCELLING"));
        var orders=new LinkedHashMap<Long,Map<String,Object>>();
        var commitments=data.db.rows("""
                SELECT * FROM wave.order_commitment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND release_id=:release
                 AND active ORDER BY order_id
                """,scope,v("release",releaseId));
        for (var row : commitments) {
            long order=number(row,"order_id");
            orders.put(order,data.db.find(ORDER,scope,order));
        }
        applyCounters(scope,id,releaseId,true,orders,fulfillment(scope,releaseId));
        for (var row : data.db.rows("""
                SELECT a.*,d.task_id FROM wave.allocation_result a JOIN wave.pick_detail d ON d.allocation_id=a.id
                WHERE a.tenant_id=:tenant_id AND a.warehouse_id=:warehouse_id AND a.release_id=:release AND a.active ORDER BY a.id
                """,scope,v("release",releaseId))) {
            reservations.cancelWave(scope,number(row,"reservation_id"));
            var task=data.db.find(TASK,scope,number(row,"task_id"));
            var after=data.db.revise(TASK,scope,task,v("status","CANCELLED"));
            taskHistory(scope,after);
            data.db.audit("CANCEL","work_task",scope,task,after);
            inactivate(scope,"wave.allocation_result",row,"allocation_result");
        }
        for (var row : commitments) {
            var before=data.db.find(ORDER_RELEASE,scope,number(row,"release_request_id"));
            var after=data.db.revise(ORDER_RELEASE,scope,before,v("status","CANCELLED"));
            data.db.audit("CANCEL","order_release_request",scope,before,after);
            inactivate(scope,"wave.order_commitment",row,"wave_order_commitment");
        }
        for (var row : data.db.rows("""
                SELECT b.* FROM wave.release_backorder x JOIN outbound.order_backorder b ON b.id=x.backorder_id
                 WHERE x.tenant_id=:tenant_id AND x.warehouse_id=:warehouse_id AND x.release_id=:id
                """,scope,v("id",releaseId))) {
            if (!"OPEN".equals(row.get("status"))) throw conflict("An associated backorder has advanced.");
            var after=data.db.revise(BACKORDER,scope,row,v("status","CANCELLED","closed_at",now(),"closed_by",data.db.actor()));
            data.db.audit("CANCEL","outbound_backorder",scope,row,after);
        }
        var reversed=data.db.revise(RELEASE_RECORD,scope,release,v("status","CANCELLED"));
        data.db.audit("CANCEL","wave_release",scope,release,reversed);
        return cancelled(scope,pending,notes,releaseId);
    }

    private Map<String,Object> cancelled(Scope scope,Map<String,Object> wave,String notes,Long release) {
        var after=data.change(scope,wave,"CANCEL",v("status","CANCELLED","hold_from",null,"notes",notes));
        data.emit(scope,"wave.cancelled",after,v("release_id",release,"reason",notes));
        return after;
    }

    @Transactional
    public Map<String,Object> hold(long tenant,long warehouse,long id,String version,Notes input,boolean resume) {
        var scope=data.locked(tenant,warehouse,HOLD);
        var wave=data.current(scope,id,version);
        var state=(String)wave.get("status");
        if (resume ? !"HELD".equals(state) : !List.of("DRAFT","PLANNED","PLAN_FAILED","RELEASE_FAILED").contains(state)) {
            throw conflict("This wave cannot change hold state.");
        }
        var after=data.change(scope,wave,resume?"RESUME":"HOLD",v("status",resume?wave.get("hold_from"):"HELD",
                "hold_from",resume?null:state,"notes",input.notes().strip()));
        data.emit(scope,resume?"wave.resumed":"wave.held",after,Map.of());
        return present(after);
    }

    private void applyCounters(Scope scope,long wave,long release,boolean reverse,Map<Long,Map<String,Object>> orders,
            List<Map<String,Object>> fulfillment) {
        data.db.count("""
                SELECT wave.apply_outbound_allocation(:tenant_id,:warehouse_id,:wave,:release,:reverse)::bigint
                """,scope,v("wave",wave,"release",release,"reverse",reverse));
        String action=reverse?"WAVE_CANCEL":"WAVE_RELEASE";
        for (var before : fulfillment) {
            var after=data.db.find("outbound.order_fulfillment",scope,number(before,"id"));
            data.db.audit(action,"outbound_fulfillment",scope,before,after);
        }
        for (var entry : orders.entrySet()) {
            var before=entry.getValue();
            var after=data.db.find(ORDER,scope,entry.getKey());
            data.db.audit(action,"outbound_order",scope,before,after);
            data.add("outbound.order_status_history",scope,v("order_id",entry.getKey(),"previous_status",before.get("status"),"status",after.get("status"),
                    "action",action,"notes","Wave "+wave));
        }
    }

    private List<Map<String,Object>> details(Scope scope,long plan) {
        return data.db.rows("""
                SELECT d.*,p.rank AS priority_rank FROM wave.plan_detail d JOIN outbound.outbound_order o ON o.id=d.order_id
                  JOIN outbound.order_priority p ON p.code=o.priority
                 WHERE d.tenant_id=:tenant_id AND d.warehouse_id=:warehouse_id AND d.plan_id=:plan ORDER BY d.id
                """,scope,v("plan",plan));
    }

    private List<Map<String,Object>> picks(Scope scope,long plan,long detail) {
        return data.db.rows("""
                SELECT c.* FROM wave.allocation_candidate c JOIN wave.allocation_request r ON r.id=c.request_id
                 WHERE c.tenant_id=:tenant_id AND c.warehouse_id=:warehouse_id AND c.plan_id=:plan
                   AND r.detail_id=:detail AND c.selected_quantity>0 ORDER BY c.rank,c.id
                """,scope,v("plan",plan,"detail",detail));
    }

    private List<Map<String,Object>> fulfillment(Scope scope,long release) {
        return data.db.rows("""
                SELECT f.* FROM outbound.order_fulfillment f WHERE f.tenant_id=:tenant_id AND f.warehouse_id=:warehouse_id
                  AND EXISTS (SELECT 1 FROM wave.allocation_result r WHERE r.tenant_id=f.tenant_id AND r.warehouse_id=f.warehouse_id
                     AND r.release_id=:release AND r.active AND r.line_id=f.line_id)
                """,scope,v("release",release));
    }

    private void inactivate(Scope scope,String table,Map<String,Object> row,String entity) {
        var before=data.db.find(table,scope,number(row,"id"));
        var after=data.db.one("UPDATE "+table+" SET active=false WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id RETURNING *",
                scope,v("id",row.get("id")),"Wave commitment");
        data.db.audit("CANCEL",entity,scope,before,after);
    }

    private void taskHistory(Scope scope,Map<String,Object> task) {
        data.db.insert("task.task_status_history",scope,v("task_id",task.get("id"),"status",task.get("status"),"actor_id",data.db.actor()));
    }

    private static String reference(long wave,long line) { return "WAVE:"+wave+":LINE:"+line; }
}
