package com.warehouseos.operations;

import com.warehouseos.administration.EnterpriseSettings;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class JobCatalog {
    static final String JOB = "scheduler.job_definition", GROUP = "scheduler.job_group",
            HOST = "scheduler.execution_host", SCHEDULE = "scheduler.job_schedule",
            EXECUTION = "scheduler.job_execution", DEPENDENCY = "scheduler.job_dependency",
            WINDOW = "scheduler.maintenance_window";
    static final String MANAGE = "console.job.manage";

    record Group(@NotBlank @Size(max=64) String code, @NotBlank @Size(max=120) String name) {}
    record Host(@NotBlank @Size(max=64) String code, @NotBlank @Size(max=40) String environment,
                @NotBlank @Size(max=64) String application, @NotEmpty @Size(max=12) List<@NotBlank String> capabilities) {}
    record Job(@NotBlank @Size(max=64) String code, @NotBlank @Size(max=40) String handler,
               @Positive Long groupId, @Positive Long hostId, @NotNull JsonNode parameters,
               @Min(1) @Max(999) int priority, @Min(1) @Max(900) int timeoutSeconds,
               @Min(1) @Max(86400) int graceSeconds, @Min(1) @Max(10) int maxAttempts) {}
    record Schedule(@Positive long jobId, @NotBlank @Size(max=10) String kind, @Size(max=120) String cron,
                    Integer intervalSeconds, @NotNull OffsetDateTime firstAt, @NotBlank @Size(max=80) String timeZone,
                    @NotBlank @Size(max=12) String misfire, @NotNull Boolean enabled) {}
    record Window(@Positive Long groupId, @NotNull OffsetDateTime startsAt, @NotNull OffsetDateTime endsAt,
                  @NotBlank @Size(max=280) String reason) {}
    record Dependency(@Positive long jobId, @Positive long prerequisiteId) {}
    record Reason(@NotBlank @Size(max=280) String reason, @NotNull @AssertTrue Boolean confirmed) {}

    private final OpsDatabase db;
    private final JobHandlers handlers;
    private final ObjectMapper json;
    private final EnterpriseSettings settings;

    JobCatalog(OpsDatabase db, JobHandlers handlers, ObjectMapper json, EnterpriseSettings settings) {
        this.db = db;
        this.handlers = handlers;
        this.json = json;
        this.settings = settings;
    }

    @Transactional
    public Map<String,Object> group(long tenant,long warehouse,Group input) {
        var scope=writer(tenant,warehouse,MANAGE);
        return add(scope,GROUP,"job_group",v("code",identifier(input.code()),"name",input.name().strip()));
    }

    @Transactional
    public Map<String,Object> host(long tenant,long warehouse,Host input) {
        var scope=writer(tenant,warehouse,"console.host.manage");
        input.capabilities().forEach(handlers::get);
        var row=db.one("""
                INSERT INTO scheduler.execution_host(tenant_id,warehouse_id,code,environment,application,capabilities)
                VALUES (:tenant_id,:warehouse_id,:code,:environment,:application,
                    ARRAY(SELECT DISTINCT jsonb_array_elements_text(CAST(:capabilities AS jsonb))))
                RETURNING id,code,environment,application,enabled,version
                """,scope,v("code",identifier(input.code()),"environment",input.environment().strip(),"application",input.application().strip(),
                "capabilities",json.writeValueAsString(input.capabilities())),"Registered execution host");
        db.audit("CREATE","execution_host",scope,null,row);
        return present(row);
    }

    @Transactional
    public Map<String,Object> hostState(long tenant,long warehouse,long id,String expected,boolean enabled,Reason reason) {
        var scope=writer(tenant,warehouse,"console.host.manage");
        var previous=current(scope,HOST,id,expected);
        var result=db.revise(HOST,scope,previous,v("enabled",enabled,"heartbeat_at",null));
        var snapshot=v("id",id,"code",result.get("code"),"enabled",enabled,"version",result.get("version"));
        auditReason(scope,enabled?"ENABLE":"DISABLE","execution_host",
                v("id",id,"code",previous.get("code"),"enabled",previous.get("enabled")),snapshot,reason);
        return present(snapshot);
    }

    @Transactional
    public Map<String,Object> job(long tenant,long warehouse,Job input) {
        var scope=writer(tenant,warehouse,MANAGE);
        JsonNode parameters = input.parameters();
        if ("OPERATIONAL_RETENTION".equals(input.handler()) && parameters.isObject() && parameters.isEmpty()) {
            parameters = json.valueToTree(Map.of("days", settings.operationalRetentionDays(scope)));
        }
        handlers.get(input.handler()).validate(parameters);
        if (input.groupId()!=null) db.find(GROUP,scope,input.groupId());
        if (input.hostId()!=null && db.count("""
                SELECT count(*) FROM scheduler.execution_host WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                AND id=:id AND enabled AND :handler=ANY(capabilities)
                """,scope,v("id",input.hostId(),"handler",input.handler()))!=1) {
            throw invalid("Choose an enabled host that advertises this handler.");
        }
        var row=db.one("""
                INSERT INTO scheduler.job_definition
                    (tenant_id,warehouse_id,code,handler,group_id,host_id,parameters,priority,timeout_seconds,grace_seconds,max_attempts)
                VALUES (:tenant_id,:warehouse_id,:code,:handler,:group,:host,CAST(:parameters AS jsonb),
                    :priority,:timeout,:grace,:attempts)
                RETURNING id,code,handler,group_id,host_id,priority,timeout_seconds,grace_seconds,max_attempts,enabled,held,version
                """,scope,v("code",identifier(input.code()),"handler",input.handler(),"group",input.groupId(),"host",input.hostId(),
                "parameters",json.writeValueAsString(parameters),"priority",input.priority(),"timeout",input.timeoutSeconds(),
                "grace",input.graceSeconds(),"attempts",input.maxAttempts()),"Job definition");
        db.audit("CREATE","job_definition",scope,null,row);
        return present(row);
    }

    @Transactional
    public Map<String,Object> schedule(long tenant,long warehouse,Long scheduleId,String expected,Schedule input) {
        var scope=writer(tenant,warehouse,MANAGE);
        var job=db.find(JOB,scope,input.jobId());
        var rule=JobSchedule.of(input.kind(),input.cron(),input.intervalSeconds(),input.firstAt().toInstant(),input.timeZone(),input.misfire());
        var fields=v("kind",rule.kind(),"cron_expression",rule.cron(),"interval_seconds",rule.seconds(),
                "first_at",at(rule.first()),"next_at",at(rule.firstFire()),"time_zone",rule.zone().getId(),"misfire",rule.misfire(),
                "enabled",input.enabled());
        if (scheduleId==null) {
            fields.put("job_id",job.get("id"));
            return add(scope,SCHEDULE,"job_schedule",fields);
        }
        var before=current(scope,SCHEDULE,scheduleId,expected);
        if (number(before,"job_id")!=input.jobId()) throw invalid("An existing schedule retains its job.");
        if (at(rule.firstFire())!=null && db.count("""
                SELECT count(*) FROM scheduler.job_execution WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND schedule_id=:id AND scheduled_at>=:first
                """,scope,v("id",scheduleId,"first",at(rule.firstFire())))>0) {
            throw invalid("Move the modified schedule past its recorded occurrences.");
        }
        return revise(scope,SCHEDULE,"job_schedule","UPDATE",before,fields);
    }

    @Transactional
    public Map<String,Object> maintenance(long tenant,long warehouse,Window input) {
        var scope=writer(tenant,warehouse,MANAGE);
        if (!input.endsAt().isAfter(input.startsAt())) throw invalid("End the window after it starts.");
        if (input.groupId()!=null) db.find(GROUP,scope,input.groupId());
        return add(scope,WINDOW,"maintenance_window",v("group_id",input.groupId(),"starts_at",input.startsAt(),
                "ends_at",input.endsAt(),"reason",input.reason().strip()));
    }

    @Transactional
    public Map<String,Object> dependency(long tenant,long warehouse,Dependency input) {
        var scope=writer(tenant,warehouse,MANAGE);
        db.find(JOB,scope,input.jobId());
        db.find(JOB,scope,input.prerequisiteId());
        if (input.jobId()==input.prerequisiteId() || db.count("""
                WITH RECURSIVE ancestors(id) AS (
                    SELECT CAST(:prerequisite AS bigint)
                    UNION
                    SELECT d.prerequisite_id FROM scheduler.job_dependency d JOIN ancestors a ON a.id=d.job_id
                      WHERE d.tenant_id=:tenant_id AND d.warehouse_id=:warehouse_id AND d.active
                ) SELECT count(*) FROM ancestors WHERE id=:job
                """,scope,v("prerequisite",input.prerequisiteId(),"job",input.jobId()))>0) {
            throw conflict("The dependency would create a cycle.");
        }
        var previous=db.optional("""
                SELECT * FROM scheduler.job_dependency WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND job_id=:job AND prerequisite_id=:prerequisite
                """,scope,v("job",input.jobId(),"prerequisite",input.prerequisiteId()));
        if (previous==null) return add(scope,DEPENDENCY,"job_dependency",v("job_id",input.jobId(),"prerequisite_id",input.prerequisiteId()));
        if (Boolean.TRUE.equals(previous.get("active"))) throw conflict("This dependency is already active.");
        return revise(scope,DEPENDENCY,"job_dependency","ENABLE",previous,v("active",true));
    }

    @Transactional
    public Map<String,Object> deactivate(long tenant,long warehouse,String resource,long id,String expected,Reason reason) {
        String table=switch (resource) {
            case "dependencies" -> DEPENDENCY;
            case "maintenance" -> WINDOW;
            default -> throw invalid("Invalid operational resource.");
        };
        var scope=writer(tenant,warehouse,MANAGE);
        var before=current(scope,table,id,expected);
        var changed=db.revise(table,scope,before,v("active",false));
        auditReason(scope,"DEACTIVATE",resource,before,changed,reason);
        return present(changed);
    }

    @Transactional
    public Map<String,Object> state(long tenant,long warehouse,long id,String expected,String command,Reason reason) {
        boolean hold=List.of("hold","resume").contains(command);
        var scope=writer(tenant,warehouse,hold?"console.job.hold":MANAGE);
        var before=current(scope,JOB,id,expected);
        var changed=db.revise(JOB,scope,before,hold?v("held","hold".equals(command)):v("enabled","enable".equals(command)));
        auditReason(scope,command.toUpperCase(java.util.Locale.ROOT),"job_definition",jobMetadata(before),jobMetadata(changed),reason);
        return present(jobMetadata(changed));
    }

    @Transactional
    public JsonNode run(long tenant,long warehouse,long id,String expected,String key,Reason reason) {
        var scope=writer(tenant,warehouse,"console.job.run");
        return db.replay(scope,"CONSOLE_JOB_RUN",key,v("job",id,"reason",reason.reason()),() -> {
            var job=current(scope,JOB,id,expected);
            if (Boolean.TRUE.equals(job.get("held"))) throw conflict("Resume the job before requesting execution.");
            if (db.count("""
                    SELECT count(*) FROM scheduler.job_execution WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                      AND job_id=:job AND status IN ('QUEUED','RUNNING','CANCEL_REQUESTED')
                    """,scope,v("job",id))>0) throw conflict("This job already has outstanding work.");
            var queued=enqueue(db,scope,job,null,Instant.now(),Instant.now(),db.actor(),db.correlation(),"QUEUED");
            auditReason(scope,"RUN","job_execution",null,queued,reason);
            return queued;
        });
    }

    @Transactional
    public Map<String,Object> recovery(long tenant,long warehouse,long id,String expected,Reason reason,boolean retry) {
        var scope=writer(tenant,warehouse,"console.job.recover");
        var before=db.one("""
                SELECT id,job_id,status,version,claim_token FROM scheduler.job_execution
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id FOR UPDATE
                """,scope,v("id",id),"Job execution");
        match(expected,number(before,"version"));
        String state=(String) before.get("status");
        Map<String,Object> changed;
        if (retry) {
            if (!List.of("FAILED","TIMED_OUT","STALE","MISFIRED").contains(state)) throw conflict("Retry a terminal unsuccessful execution.");
            if (db.count("""
                    SELECT count(*) FROM scheduler.job_attempt WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND execution_id=:id
                    """,scope,v("id",id))>=number(db.find(EXECUTION,scope,id),"max_attempts")) throw conflict("The attempt budget is exhausted.");
            changed=executionMetadata(db.revise(EXECUTION,scope,before,v("status","QUEUED","available_at",at(Instant.now()),
                    "completed_at",null,"result_code",null,"result_count",null)));
        } else {
            if (!List.of("QUEUED","RUNNING").contains(state)) throw conflict("Only queued or running work can be cancelled.");
            changed=executionMetadata(db.revise(EXECUTION,scope,before,"RUNNING".equals(state)
                    ?v("status","CANCEL_REQUESTED"):v("status","CANCELLED","completed_at",at(Instant.now()),"result_code","OPERATOR_CANCELLED")));
        }
        auditReason(scope,retry?"RETRY":"CANCEL","job_execution",v("id",id,"status",state),changed,reason);
        return present(changed);
    }

    static Map<String,Object> enqueue(OpsDatabase db,Scope scope,Map<String,Object> job,Long schedule,
            Instant scheduled,Instant ready,Long actor,UUID correlation,String status) {
        return db.one("""
                INSERT INTO scheduler.job_execution(tenant_id,warehouse_id,job_id,schedule_id,requested_by,correlation_id,
                  scheduled_at,available_at,grace_at,status,handler,parameters,priority,timeout_seconds,max_attempts,completed_at,result_code)
                SELECT :tenant_id,:warehouse_id,j.id,:schedule,:actor,:correlation,:scheduled,:available,:grace,
                  :status,j.handler,j.parameters,j.priority,j.timeout_seconds,j.max_attempts,:completed,:result
                  FROM scheduler.job_definition j WHERE j.tenant_id=:tenant_id AND j.warehouse_id=:warehouse_id AND j.id=:job
                RETURNING id,job_id,schedule_id,status,version,correlation_id,scheduled_at
                """,scope,v("job",job.get("id"),"schedule",schedule,"actor",actor,"correlation",correlation,"scheduled",at(scheduled),
                "available",at(ready),"grace",at(ready.plusSeconds(number(job,"grace_seconds"))),"status",status,
                "completed","MISFIRED".equals(status)?at(ready):null,"result","MISFIRED".equals(status)?"MISFIRE_SKIPPED":null),"Queued execution");
    }

    static OffsetDateTime at(Instant instant) {
        return instant==null?null:instant.atOffset(ZoneOffset.UTC);
    }

    static Instant instant(Object timestamp) {
        return timestamp instanceof OffsetDateTime value?value.toInstant():((java.sql.Timestamp)timestamp).toInstant();
    }

    static String identifier(String input) {
        String normalized=input.strip().toUpperCase(java.util.Locale.ROOT);
        if (!normalized.matches("[A-Z0-9_-]{1,64}")) throw invalid("Use letters, digits, hyphens or underscores for the code.");
        return normalized;
    }

    private Map<String,Object> current(Scope scope,String table,long id,String expected) {
        var row=db.find(table,scope,id);
        match(expected,number(row,"version"));
        return row;
    }

    private Map<String,Object> add(Scope scope,String table,String entity,Map<String,Object> fields) {
        var row=db.insert(table,scope,fields);
        db.audit("CREATE",entity,scope,null,row);
        return present(row);
    }

    private Map<String,Object> revise(Scope scope,String table,String entity,String action,Map<String,Object> before,Map<String,Object> fields) {
        var row=db.revise(table,scope,before,fields);
        db.audit(action,entity,scope,before,row);
        return present(row);
    }

    private void auditReason(Scope scope,String action,String entity,Map<String,Object> before,Map<String,Object> after,Reason reason) {
        var attributed=new java.util.LinkedHashMap<>(after);
        attributed.put("reason",reason.reason().strip());
        db.audit(action,entity,scope,before,attributed);
    }

    private static Map<String,Object> executionMetadata(Map<String,Object> row) {
        return v("id",row.get("id"),"job_id",row.get("job_id"),"status",row.get("status"),"version",row.get("version"));
    }

    private static Map<String,Object> jobMetadata(Map<String,Object> row) {
        return v("id",row.get("id"),"code",row.get("code"),"held",row.get("held"),"enabled",row.get("enabled"),"version",row.get("version"));
    }

    private Scope writer(long tenant,long warehouse,String permission) {
        var scope=db.scope(tenant,warehouse,permission);
        db.lock(scope);
        return scope;
    }
}
