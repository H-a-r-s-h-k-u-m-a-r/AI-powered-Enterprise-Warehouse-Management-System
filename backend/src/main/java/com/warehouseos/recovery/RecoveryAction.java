package com.warehouseos.recovery;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;

import static com.warehouseos.inbound.OpsDatabase.*;

enum RecoveryAction {
    RETRY_JOB("JOB_EXECUTION", "scheduler.job_execution", "console.read", "console.job.recover", 2,
            Set.of("FAILED","TIMED_OUT","STALE","MISFIRED"),
            "Queue the same unsuccessful health-check execution within its existing attempt budget.",
            "Confirm a new successful attempt for the same execution."),
    RETRY_INTEGRATION_MESSAGE("INTEGRATION_MESSAGE", "integration.message", "integration.read", "integration.replay", 3,
            Set.of("FAILED","DEAD_LETTER","RETRY_WAIT"),
            "Requeue the pinned original message through Integrator.",
            "Confirm a new processed attempt for the original message."),
    REPLAY_SHIPMENT_DELIVERY("SHIPMENT_DELIVERY", "event.outbox_delivery", "integration.read", "integration.replay", 3,
            Set.of("DEAD_LETTER","RETRY_WAIT"),
            "Replay the existing shipment event with its original deduplication key.",
            "Confirm matching acknowledgement on a new attempt and unchanged shipment deduction evidence."),
    REPLAN_WAVE("WAVE", "wave.wave_header", "wave.read", "wave.plan", 1,
            Set.of("DRAFT","PLANNED","PLAN_FAILED","RELEASE_FAILED"),
            "Create a fresh plan for unreleased demand.",
            "Confirm the new active plan and absence of committed allocations from this command.");

    static final int TIMEOUT_SECONDS = 15;
    static final int DEFAULT_APPROVAL_SECONDS = 900;
    final String source, table, read, write, expected, verification;
    final int minimumRisk;
    final Set<String> eligible;

    RecoveryAction(String source,String table,String read,String write,int risk,Set<String> states,String expected,String verification) {
        this.source=source;
        this.table=table;
        this.read=read;
        this.write=write;
        this.minimumRisk=risk;
        this.eligible=states;
        this.expected=expected;
        this.verification=verification;
    }

    static String riskName(int risk) {
        return List.of("LOW","MODERATE","HIGH","CRITICAL","PROHIBITED").get(risk-1);
    }

    List<String> businessPermissions(Map<String,Object> before) {
        if ((this==RETRY_INTEGRATION_MESSAGE || this==REPLAY_SHIPMENT_DELIVERY) && "DEAD_LETTER".equals(before.get("status"))) {
            return List.of(read,write,"integration.dead_letter");
        }
        return List.of(read,write);
    }

    Map<String,Object> snapshot(OpsDatabase db,Scope scope,long target,boolean lock) {
        var args=v("target",target);
        String columns=switch (this) {
            case RETRY_JOB -> "id,status,version,job_id,max_attempts,handler";
            case RETRY_INTEGRATION_MESSAGE -> "id,status,version,attempt_count,error_code";
            case REPLAY_SHIPMENT_DELIVERY -> "id,status,version,event_id,subscription_id,attempt_count";
            case REPLAN_WAVE -> "id,status,version,active_plan_id";
        };
        var row=db.one("SELECT "+columns+" FROM "+table+" WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:target"
                +(lock?" FOR UPDATE":""),scope,args,"Affected recovery target");
        switch (this) {
            case RETRY_JOB -> {
                row.put("attempt_count",db.count("""
                        SELECT count(*) FROM scheduler.job_attempt WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND execution_id=:target
                        """,scope,args));
                row.put("outstanding",db.count("""
                        SELECT count(*) FROM scheduler.job_execution e JOIN scheduler.job_execution target
                            ON (e.tenant_id,e.warehouse_id,e.job_id)=(target.tenant_id,target.warehouse_id,target.job_id)
                        WHERE e.tenant_id=:tenant_id AND e.warehouse_id=:warehouse_id AND target.id=:target
                        AND e.id<>target.id AND e.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED')
                        """,scope,args));
                var job=db.one("""
                        SELECT enabled,held,version AS definition_version FROM scheduler.job_definition
                        WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:job
                        """,scope,v("job",row.get("job_id")),"Job definition");
                row.putAll(job);
            }
            case RETRY_INTEGRATION_MESSAGE -> { }
            case REPLAY_SHIPMENT_DELIVERY -> {
                var event=db.one("""
                        SELECT e.event_type,e.aggregate_type,e.aggregate_id,i.acknowledgement,
                            s.status AS shipment_status,
                            (SELECT count(*) FROM shipping.confirmation_line l JOIN shipping.confirmation c
                              ON (c.tenant_id,c.warehouse_id,c.id)=(l.tenant_id,l.warehouse_id,l.confirmation_id)
                              JOIN inventory.inventory_transaction x ON (x.tenant_id,x.warehouse_id,x.id)=
                                (l.tenant_id,l.warehouse_id,l.ledger_transaction_id)
                              WHERE c.tenant_id=e.tenant_id AND c.warehouse_id=e.warehouse_id
                                AND c.shipment_id=e.aggregate_id AND x.action='SHIP') AS shipment_deductions
                        FROM event.outbox_event e JOIN event.delivery_subscription sub
                          ON (sub.tenant_id,sub.warehouse_id,sub.id)=(e.tenant_id,e.warehouse_id,:subscription)
                        JOIN integration.interface_definition i ON (i.tenant_id,i.warehouse_id,i.id)=(sub.tenant_id,sub.warehouse_id,sub.interface_id)
                        LEFT JOIN shipping.shipment s ON (s.tenant_id,s.warehouse_id,s.id)=(e.tenant_id,e.warehouse_id,e.aggregate_id)
                        WHERE e.tenant_id=:tenant_id AND e.warehouse_id=:warehouse_id AND e.id=:event
                        """,scope,v("subscription",row.get("subscription_id"),"event",row.get("event_id")),"Original event delivery");
                row.putAll(event);
                row.put("matching_ack",db.count("""
                        SELECT count(*) FROM event.delivery_acknowledgement a JOIN event.delivery_attempt x
                         ON (x.tenant_id,x.warehouse_id,x.id)=(a.tenant_id,a.warehouse_id,a.attempt_id)
                        WHERE a.tenant_id=:tenant_id AND a.warehouse_id=:warehouse_id AND x.delivery_id=:target
                          AND x.attempt_number=:attempt AND a.external_event_id=:event
                        """,scope,v("target",target,"attempt",row.get("attempt_count"),"event",row.get("event_id").toString())));
            }
            case REPLAN_WAVE -> row.put("active_allocations",db.count("""
                    SELECT count(*) FROM wave.allocation_result WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                        AND wave_id=:target AND active
                    """,scope,args));
        }
        return present(row);
    }

    void requireEligible(Map<String,Object> snapshot) {
        if (!eligible.contains(snapshot.get("status"))) throw conflict("The source is outside its eligible recovery state.");
        switch (this) {
            case RETRY_JOB -> {
                if (!"HEALTH_CHECK".equals(snapshot.get("handler"))) throw conflict("Use Console to review this handler's recovery requirements.");
                if (!Boolean.TRUE.equals(snapshot.get("enabled")) || Boolean.TRUE.equals(snapshot.get("held"))
                        || numeric(snapshot,"attempt_count")>=numeric(snapshot,"max_attempts") || numeric(snapshot,"outstanding")>0) {
                    throw conflict("The job needs an enabled unheld definition, attempt budget and no conflicting execution.");
                }
            }
            case RETRY_INTEGRATION_MESSAGE -> {
                if (Set.of("INVALID_TRANSFORMATION","DOMAIN_VALIDATION_REJECTED","UNSUPPORTED_TRANSACTION_TYPE")
                        .contains(String.valueOf(snapshot.get("error_code")))) throw conflict("The pinned payload requires a specialist correction.");
            }
            case REPLAY_SHIPMENT_DELIVERY -> {
                if (!"shipment.confirmed".equals(snapshot.get("event_type")) || !"shipment".equals(snapshot.get("aggregate_type"))
                        || !"EVENT_ID".equals(snapshot.get("acknowledgement")) || !"CONFIRMED".equals(snapshot.get("shipment_status"))
                        || numeric(snapshot,"shipment_deductions")<1) throw conflict("Replay requires a confirmed shipment and matching acknowledgement policy.");
            }
            case REPLAN_WAVE -> {
                if (numeric(snapshot,"active_allocations")!=0) throw conflict("The wave has committed stock.");
            }
        }
    }

    static long numeric(Map<String,?> values,String key) { return Long.parseLong(values.get(key).toString()); }
}
