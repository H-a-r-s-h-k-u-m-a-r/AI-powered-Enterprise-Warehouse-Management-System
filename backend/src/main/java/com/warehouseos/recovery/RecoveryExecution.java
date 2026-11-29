package com.warehouseos.recovery;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import com.warehouseos.operations.ApprovedRecoveryOperations;
import com.warehouseos.wave.WavePlanning;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.recovery.RecoveryAction.numeric;
import static com.warehouseos.recovery.RecoveryStore.*;

@Service
@Profile("local")
class RecoveryExecution {
    record Command(@Min(1) int revision,@Min(1) @Max(3) int sequence,@AssertTrue boolean confirmed) implements ExactInput {}
    record Claim(UUID id,Map<String,Object> result) {}

    private final RecoveryStore store;
    private final OpsDatabase db;
    private final ApprovedRecoveryOperations operations;
    private final WavePlanning waves;

    RecoveryExecution(RecoveryStore store,OpsDatabase db,ApprovedRecoveryOperations operations,WavePlanning waves) {
        this.store=store;
        this.db=db;
        this.operations=operations;
        this.waves=waves;
    }

    @Transactional(timeout=RecoveryAction.TIMEOUT_SECONDS)
    public Claim claim(Scope scope,long id,Command command) {
        if (!command.confirmed()) throw invalid("Confirm the exact plan and step before execution.");
        var request=store.request(scope,id,true);
        if (number(request,"revision")!=command.revision()) throw stalePlan();
        var steps=store.steps(scope,request);
        store.requirePlanRead(scope,steps);
        store.requireActor(scope,db.actor(),store.participantPermissions(EXECUTE,steps));
        var existing=store.receipt(scope,request,command.sequence());
        if (existing!=null) return new Claim(null,existing);
        if (!"APPROVED".equals(request.get("status")) || number(request,"next_step")!=command.sequence()) {
            throw conflict("An unused approval for the current step is required.");
        }
        if (!store.currentApproval(scope,request)) {
            String status=command.sequence()==1?"EXPIRED":"PARTIAL";
            store.transition(scope,request,status,"EXPIRE",v("sequence",command.sequence()));
            return new Claim(null,v("status",status,"code","APPROVAL_EXPIRED"));
        }
        assertParticipants(scope,request,steps);
        var token=UUID.randomUUID();
        var args=key(request);
        args.putAll(v("attempt",token,"sequence",command.sequence(),"actor",db.actor(),"correlation",db.correlation()));
        db.execute("""
                INSERT INTO recovery.attempt(id,tenant_id,warehouse_id,request_id,revision,sequence,executor_id,correlation_id)
                VALUES (:attempt,:tenant_id,:warehouse_id,:id,:revision,:sequence,:actor,:correlation)
                """,scope,args);
        db.execute("""
                UPDATE recovery.request SET version=version+1,status='RUNNING',claim=:attempt,
                    lease_until=clock_timestamp()+interval '25 seconds'
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id
                """,scope,args);
        store.history(scope,request,"EXECUTION_CLAIMED",v("attempt",token,"step",command.sequence()));
        return new Claim(token,null);
    }

    @Transactional(timeout=RecoveryAction.TIMEOUT_SECONDS)
    public Map<String,Object> execute(Scope scope,long id,Command command,UUID token) {
        db.rows("SELECT set_config('lock_timeout','3s',true), set_config('statement_timeout','12s',true)",scope,Map.of());
        var request=store.request(scope,id,true);
        if (!token.equals(request.get("claim")) || !liveLease(scope,id)) throw conflict("The recovery execution lease is unavailable.");
        db.lock(scope);
        var steps=store.steps(scope,request);
        assertParticipants(scope,request,steps);
        store.assertCurrentPlan(scope,request,steps);
        var step=steps.get(command.sequence()-1);
        var action=action(step);
        long target=number(step,"target_id");
        store.assertSnapshot(step,action.snapshot(db,scope,target,true));
        db.execute("LOCK TABLE iam.user_profile, iam.user_role, iam.role_permission IN SHARE MODE",scope,Map.of());
        assertParticipants(scope,request,steps);
        if (!store.currentApproval(scope,request)) throw conflict("The approval expired before execution.");
        if (!liveLease(scope,id)) throw conflict("The recovery execution lease expired before execution.");
        String revision="\""+step.get("target_version")+"\"";
        long tenant=scope.tenantId(), warehouse=scope.warehouseId();
        String reason="Approved recovery "+id+" revision "+command.revision()+" step "+command.sequence();
        switch (action) {
            case RETRY_JOB -> operations.retryJob(tenant,warehouse,target,revision,reason);
            case RETRY_INTEGRATION_MESSAGE -> operations.retryMessage(tenant,warehouse,target,revision,reason);
            case REPLAY_SHIPMENT_DELIVERY -> operations.replayDelivery(tenant,warehouse,target,revision,reason);
            case REPLAN_WAVE -> waves.plan(tenant,warehouse,target,revision);
        }
        var after=action.snapshot(db,scope,target,false);
        boolean failed=action==RecoveryAction.REPLAN_WAVE && !"PLANNED".equals(after.get("status"));
        String next=failed?(command.sequence()==1?"FAILED":"PARTIAL"):command.sequence()==steps.size()?"EXECUTED":"APPROVED";
        var result=v("requestId",Long.toString(id),"revision",command.revision(),"sequence",command.sequence(),
                "action",action.name(),"targetId",Long.toString(target),"status",next,"attemptId",token.toString(),
                "idempotencyKey",step.get("idempotency_key").toString(),"correlationId",db.correlation().toString(),"after",after);
        var args=key(request);
        args.putAll(v("sequence",command.sequence(),"attempt",token,"result",store.json(result)));
        db.execute("""
                INSERT INTO recovery.receipt(tenant_id,warehouse_id,request_id,revision,sequence,attempt_id,result)
                VALUES (:tenant_id,:warehouse_id,:id,:revision,:sequence,:attempt,CAST(:result AS jsonb))
                """,scope,args);
        var changed=db.revise(REQUEST,scope,request,v("status",next,"claim",null,"lease_until",null,"next_step",command.sequence()+1));
        store.history(scope,changed,failed?"DOMAIN_FAILED":"STEP_COMMITTED",
                v("sequence",command.sequence(),"attempt",token,"status",next,"targetId",Long.toString(target)));
        db.audit("RECOVERY_STEP","recovery_request",scope,v("id",id,"status","RUNNING"),
                v("id",id,"status",next,"attempt",token,"action",action.name()));
        db.event(failed?"recovery.step.failed":"recovery.step.executed","recovery_request",scope,id,
                v("revision",command.revision(),"sequence",command.sequence(),"operation",action.name(),"attemptId",token));
        return result;
    }

    @Transactional(timeout=5)
    public void recordFailure(Scope scope,long id,UUID token,boolean definite,String code) {
        var request=store.request(scope,id,true);
        if (!token.equals(request.get("claim"))) return;
        String next=definite?(number(request,"next_step")==1?"FAILED":"PARTIAL"):"OUTCOME_UNKNOWN";
        store.transition(scope,request,next,"EXECUTION_INTERRUPTED",v("attempt",token,"code",code,"escalation","Reconcile or use the specialist process."));
    }

    @Transactional(timeout=10)
    public Map<String,Object> reconcile(Scope scope,long id) {
        store.requireActor(scope,db.actor(),List.of(READ,VERIFY,"support.read","support.evidence"));
        var request=store.request(scope,id,true);
        var steps=store.steps(scope,request);
        store.requirePlanRead(scope,steps);
        if ("RUNNING".equals(request.get("status")) && !liveLease(scope,id)) {
            request=store.transition(scope,request,"OUTCOME_UNKNOWN","LEASE_EXPIRED",v("attempt",request.get("claim")));
        }
        if (!"OUTCOME_UNKNOWN".equals(request.get("status"))) throw conflict("No unknown outcome is available for reconciliation.");
        int current=(int)number(request,"next_step");
        var step=steps.get(current-1);
        db.lock(scope);
        Map<String,Object> now;
        try {
            now=action(step).snapshot(db,scope,number(step,"target_id"),true);
        } catch (CatalogNotFound absent) {
            now=Map.of();
        }
        if (store.receipt(scope,request,current)==null && store.before(step).equals(store.read(store.json(now)))) {
            String next=current==1?"REVISION_REQUIRED":"PARTIAL";
            return summary(store.transition(scope,request,next,"NO_COMMITTED_EFFECT",v("sequence",current)));
        }
        store.history(scope,request,"RECONCILIATION_INCONCLUSIVE",v("sequence",current,"after",now,"escalation","Specialist review required."));
        return summary(request);
    }

    @Transactional(timeout=10)
    public Map<String,Object> verify(Scope scope,long id) {
        store.requireActor(scope,db.actor(),List.of(READ,VERIFY,"support.read","support.evidence"));
        var request=store.request(scope,id,true);
        var steps=store.steps(scope,request);
        store.requirePlanRead(scope,steps);
        String state=(String)request.get("status");
        if (!List.of("EXECUTED","FAILED","PARTIAL","VERIFIED","UNRESOLVED","INSUFFICIENT_EVIDENCE").contains(state)) {
            throw conflict("Complete or reconcile execution before verification.");
        }
        db.lock(scope);
        var symptom=db.optional("""
                SELECT r.id,r.status,p.verification FROM support.investigation r
                JOIN support.investigation_report p ON (p.tenant_id,p.warehouse_id,p.investigation_id)=(r.tenant_id,r.warehouse_id,r.id)
                WHERE r.tenant_id=:tenant_id AND r.warehouse_id=:warehouse_id AND r.baseline_id=:baseline
                  AND p.created_at>(SELECT max(created_at) FROM recovery.receipt
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND request_id=:request AND revision=:revision)
                  AND r.status IN ('COMPLETE','PARTIAL') ORDER BY r.id DESC LIMIT 1
                """,scope,v("baseline",request.get("investigation_id"),"request",id,"revision",request.get("revision")));
        String outcome="VERIFIED";
        int count=0;
        for (var step:steps) {
            int sequence=(int)number(step,"sequence");
            var receipt=store.receipt(scope,request,sequence);
            if (receipt==null) continue;
            count++;
            var action=action(step);
            Map<String,Object> now;
            try {
                now=action.snapshot(db,scope,number(step,"target_id"),false);
            } catch (CatalogNotFound absent) {
                now=Map.of();
            }
            String check=now.isEmpty() || symptom==null ? "INSUFFICIENT_EVIDENCE"
                    : confirms(scope,action,store.before(step),receipt,now) && "RESOLVED".equals(symptom.get("verification"))
                    ? "VERIFIED":"UNRESOLVED";
            if ("UNRESOLVED".equals(check) || "VERIFIED".equals(outcome)) outcome=check;
            var args=key(request);
            args.putAll(v("sequence",sequence,"actor",db.actor(),"outcome",check,"correlation",db.correlation(),
                    "after",store.json(v("target",now,"symptom",symptom==null?null:present(symptom)))));
            db.execute("""
                    INSERT INTO recovery.verification(tenant_id,warehouse_id,request_id,revision,sequence,actor_id,outcome,correlation_id,after_state)
                    VALUES (:tenant_id,:warehouse_id,:id,:revision,:sequence,:actor,:outcome,:correlation,CAST(:after AS jsonb))
                    """,scope,args);
        }
        if (count==0) throw conflict("There are no committed recovery results to verify.");
        if (List.of("FAILED","PARTIAL").contains(state)) outcome=state;
        return summary(store.transition(scope,request,outcome,"VERIFICATION_RECORDED",v("stepsChecked",count)));
    }

    private boolean confirms(Scope scope,RecoveryAction action,Map<String,Object> before,Map<String,Object> receipt,Map<String,Object> now) {
        return switch(action) {
            case RETRY_JOB -> "SUCCEEDED".equals(now.get("status")) && newAttempt(before,now);
            case RETRY_INTEGRATION_MESSAGE -> "PROCESSED".equals(now.get("status")) && newAttempt(before,now);
            case REPLAY_SHIPMENT_DELIVERY -> "ACKNOWLEDGED".equals(now.get("status")) && newAttempt(before,now)
                    && numeric(now,"matching_ack")>0 && before.get("event_id").equals(now.get("event_id"))
                    && numeric(before,"shipment_deductions")==numeric(now,"shipment_deductions") && "CONFIRMED".equals(now.get("shipment_status"));
            case REPLAN_WAVE -> "PLANNED".equals(now.get("status")) && numeric(now,"active_allocations")==0
                    && now.get("active_plan_id")!=null && receipt.get("after") instanceof Map<?,?> after
                    && now.get("active_plan_id").equals(after.get("active_plan_id"))
                    && db.count("""
                            SELECT count(*) FROM inventory.inventory_transaction
                            WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND correlation_id=:correlation
                            """,scope,v("correlation",UUID.fromString((String)receipt.get("correlationId"))))==0;
        };
    }

    private boolean newAttempt(Map<String,Object> before,Map<String,Object> now) {
        return numeric(now,"attempt_count")>numeric(before,"attempt_count");
    }

    private void assertParticipants(Scope scope,Map<String,Object> request,List<Map<String,Object>> steps) {
        var approval=store.approval(scope,request);
        if (approval==null) throw conflict("The current plan has no approval.");
        store.requireActor(scope,number(request,"requester_id"),store.participantPermissions(CREATE,steps));
        store.requireActor(scope,number(approval,"actor_id"),store.participantPermissions(APPROVE,steps));
        store.requireActor(scope,db.actor(),store.participantPermissions(EXECUTE,steps));
    }

    private boolean liveLease(Scope scope,long id) {
        return db.count("SELECT count(*) FROM recovery.request"+SCOPED+"AND id=:id AND lease_until>clock_timestamp()",scope,v("id",id))==1;
    }

    private static ResponseStatusException stalePlan() {
        return new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,"Reload and confirm the current plan revision.");
    }
}
