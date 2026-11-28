package com.warehouseos.operations;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.operations.JobCatalog.*;

@Service
@Profile("local")
class JobQueue {
    static final int LEASE_SECONDS=25;
    record Claim(Scope scope,long execution,long attempt,UUID token,UUID correlation,String handler,
                 tools.jackson.databind.JsonNode parameters,Instant deadline) {}
    private final OpsDatabase db;
    private final ObjectMapper json;

    JobQueue(OpsDatabase db,ObjectMapper json) {
        this.db=db;
        this.json=json;
    }

    @Transactional
    public void heartbeat(String host) {
        db.execute("""
                UPDATE scheduler.execution_host SET heartbeat_at=clock_timestamp()
                WHERE code=:host AND enabled
                """,Scope.global(),v("host",host));
    }

    @Transactional
    public int enqueueDue(Instant clock) {
        var due=db.rows("""
                SELECT s.*, j.grace_seconds FROM scheduler.job_schedule s
                  JOIN scheduler.job_definition j ON (j.tenant_id,j.warehouse_id,j.id)=(s.tenant_id,s.warehouse_id,s.job_id)
                WHERE s.enabled AND s.next_at<=:now AND j.enabled AND NOT j.held
                ORDER BY s.next_at,s.id LIMIT 20 FOR UPDATE OF s SKIP LOCKED
                """,Scope.global(),v("now",at(clock)));
        for (var row:due) {
            var at=instant(row.get("next_at"));
            boolean late=clock.isAfter(at.plusSeconds(number(row,"grace_seconds")));
            var rule=JobSchedule.of((String)row.get("kind"),(String)row.get("cron_expression"),
                    (Integer)row.get("interval_seconds"),instant(row.get("first_at")),(String)row.get("time_zone"),(String)row.get("misfire"));
            var scope=scopeOf(row);
            boolean skip=late && "SKIP".equals(rule.misfire());
            var job=v("id",row.get("job_id"),"grace_seconds",row.get("grace_seconds"));
            enqueue(db,scope,job,number(row,"id"),at,late?clock:at,null,UUID.randomUUID(),skip?"MISFIRED":"QUEUED");
            db.execute("""
                    UPDATE scheduler.job_schedule SET next_at=:next WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id
                    """,scope,v("id",row.get("id"),"next",at(rule.nextAfter(late?clock:at))));
        }
        return due.size();
    }

    @Transactional
    public Claim claim(String code,Instant clock) {
        var row=db.optional("""
                SELECT e.*,h.id AS selected_host,e.parameters::text AS job_parameters
                FROM scheduler.job_execution e
                JOIN scheduler.job_definition j ON (j.tenant_id,j.warehouse_id,j.id)=(e.tenant_id,e.warehouse_id,e.job_id)
                JOIN scheduler.execution_host h ON (h.tenant_id,h.warehouse_id)=(e.tenant_id,e.warehouse_id)
                  AND h.code=:host AND h.enabled AND e.handler=ANY(h.capabilities) AND (j.host_id IS NULL OR j.host_id=h.id)
                WHERE e.status='QUEUED' AND e.available_at<=:now AND NOT j.held
                  AND NOT EXISTS (
                     SELECT 1 FROM scheduler.job_execution active WHERE active.tenant_id=e.tenant_id AND active.warehouse_id=e.warehouse_id
                      AND active.job_id=e.job_id AND active.status IN ('RUNNING','CANCEL_REQUESTED'))
                  AND NOT EXISTS (
                     SELECT 1 FROM scheduler.maintenance_window m WHERE m.tenant_id=e.tenant_id AND m.warehouse_id=e.warehouse_id
                       AND (m.group_id IS NULL OR m.group_id=j.group_id) AND m.active AND m.starts_at<=:now AND m.ends_at>:now)
                  AND NOT EXISTS (
                     SELECT 1 FROM scheduler.job_dependency d WHERE d.tenant_id=e.tenant_id AND d.warehouse_id=e.warehouse_id
                       AND d.job_id=e.job_id AND d.active AND
                         (SELECT p.status FROM scheduler.job_execution p WHERE p.tenant_id=d.tenant_id AND p.warehouse_id=d.warehouse_id
                          AND p.job_id=d.prerequisite_id ORDER BY p.id DESC LIMIT 1) IS DISTINCT FROM 'SUCCEEDED')
                ORDER BY e.priority,e.available_at,e.id
                LIMIT 1 FOR UPDATE OF e,j SKIP LOCKED
                """,Scope.global(),v("host",code,"now",at(clock)));
        if (row==null) return null;
        var scope=scopeOf(row);
        long execution=number(row,"id");
        var token=UUID.randomUUID();
        var deadline=clock.plusSeconds(number(row,"timeout_seconds"));
        db.revise(EXECUTION,scope,row,v("status","RUNNING","host_id",row.get("selected_host"),"claim_token",token,
                "lease_until",at(clock.plusSeconds(LEASE_SECONDS)),"deadline_at",at(deadline),"started_at",at(clock)));
        var attempt=db.one("""
                INSERT INTO scheduler.job_attempt(tenant_id,warehouse_id,execution_id,host_id,attempt_number,started_at,status)
                SELECT :tenant_id,:warehouse_id,:execution,:host,COALESCE(max(attempt_number),0)+1,:now,'RUNNING'
                FROM scheduler.job_attempt WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND execution_id=:execution
                RETURNING id
                """,scope,v("execution",execution,"host",row.get("selected_host"),"now",at(clock)),"Job attempt");
        return new Claim(scope,execution,number(attempt,"id"),token,(UUID)row.get("correlation_id"),
                (String)row.get("handler"),json.readTree((String)row.get("job_parameters")),deadline);
    }

    @Transactional
    public String keepAlive(Claim claim,Instant clock) {
        var row=db.optional("""
                UPDATE scheduler.job_execution SET lease_until=:lease
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id AND claim_token=:token
                  AND lease_until>:now AND status IN ('RUNNING','CANCEL_REQUESTED') RETURNING status
                """,claim.scope(),v("id",claim.execution(),"token",claim.token(),"now",at(clock),"lease",at(clock.plusSeconds(LEASE_SECONDS))));
        return row==null?"STALE":(String)row.get("status");
    }

    @Transactional
    public void finish(Claim claim,String outcome,String code,Long measured,Instant clock) {
        var scope=claim.scope();
        var row=db.optional("""
                SELECT id,status,version FROM scheduler.job_execution
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id AND claim_token=:token
                    AND lease_until>:now FOR UPDATE
                """,scope,v("id",claim.execution(),"token",claim.token(),"now",at(clock)));
        if (row==null) return;
        boolean completed="SUCCEEDED".equals(outcome);
        if (clock.isAfter(claim.deadline())) {
            outcome="TIMED_OUT";
            code=completed?"DEADLINE_EXCEEDED_COMPLETED":"DEADLINE_EXCEEDED";
        } else if ("CANCEL_REQUESTED".equals(row.get("status")) && completed) {
            code="FINISHED_AFTER_CANCEL_REQUEST";
        } else if ("CANCEL_REQUESTED".equals(row.get("status")) && "INTERRUPTED".equals(code)) {
            outcome="CANCELLED";
            code="INTERRUPTED_BY_REQUEST";
        }
        complete(scope,row,claim.attempt(),outcome,code,measured,clock,claim.correlation());
    }

    @Transactional
    public int recoverExpired(Instant clock) {
        var expired=db.rows("""
                SELECT e.id,e.tenant_id,e.warehouse_id,e.status,e.version,e.correlation_id,a.id AS attempt_id
                FROM scheduler.job_execution e JOIN scheduler.job_attempt a
                  ON a.execution_id=e.id AND a.tenant_id=e.tenant_id AND a.warehouse_id=e.warehouse_id AND a.status='RUNNING'
                WHERE e.status IN ('RUNNING','CANCEL_REQUESTED') AND e.lease_until<=:now
                ORDER BY e.lease_until,e.id LIMIT 20 FOR UPDATE OF e SKIP LOCKED
                """,Scope.global(),v("now",at(clock)));
        for (var row:expired) complete(scopeOf(row),row,number(row,"attempt_id"),"STALE","EXECUTION_LEASE_EXPIRED",null,clock,
                (UUID)row.get("correlation_id"));
        return expired.size();
    }

    private void complete(Scope scope,Map<String,Object> row,long attempt,String state,String code,Long count,Instant clock,UUID correlation) {
        db.revise(EXECUTION,scope,row,v("status",state,"claim_token",null,"lease_until",null,"deadline_at",null,
                "completed_at",at(clock),"result_code",code,"result_count",count));
        db.execute("""
                UPDATE scheduler.job_attempt SET status=:status,result_code=:code,finished_at=:now
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:attempt AND status='RUNNING'
                """,scope,v("status",state,"code",code,"now",at(clock),"attempt",attempt));
        db.insert("monitoring.operational_log",scope,v("execution_id",row.get("id"),"service","scheduler",
                "severity",List.of("SUCCEEDED","CANCELLED").contains(state)?"INFO":"ERROR","code",code,
                "measured_count",count,"correlation_id",correlation));
    }

    static Scope scopeOf(Map<String,Object> row) {
        return new Scope(number(row,"tenant_id"),null,number(row,"warehouse_id"));
    }
}
