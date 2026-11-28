package com.warehouseos.operations;

import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import com.warehouseos.operations.JobHandlers.Work;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class WarehouseHealth implements JobHandlers.Handler {
    private record Spec(String query,String unit,long threshold,boolean minimum) {}
    record Definition(@NotBlank String code,@Min(0) Long threshold,@NotNull Boolean enabled) {}

    private static final Map<String,Spec> CHECKS=Map.ofEntries(
            Map.entry("DATABASE",new Spec("SELECT 1","boolean",1,true)),
            Map.entry("SCHEDULER",new Spec("""
                SELECT count(*) FROM scheduler.job_execution WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND status='QUEUED' AND grace_at<statement_timestamp()
                ""","waiting",0,false)),
            Map.entry("HOST_HEARTBEAT",new Spec("""
                SELECT count(*) FROM scheduler.execution_host WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND enabled AND heartbeat_at>statement_timestamp()-interval '30 seconds'
                ""","hosts",1,true)),
            Map.entry("INTEGRATION_PROCESSING",new Spec("""
                SELECT count(*) FROM integration.message WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND status IN ('RECEIVED','RETRY_WAIT') AND available_at<statement_timestamp()-interval '5 minutes'
                ""","pending",0,false)),
            Map.entry("OUTBOX_BACKLOG",new Spec("""
                SELECT count(*) FROM event.outbox_delivery WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND status NOT IN ('ACKNOWLEDGED','DELIVERED')
                ""","deliveries",100,false)),
            Map.entry("FAILED_TRANSACTIONS",new Spec("""
                SELECT count(*) FROM integration.message WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND status IN ('FAILED','DEAD_LETTER')
                ""","messages",0,false)),
            Map.entry("ORDER_INTAKE_FRESHNESS",new Spec("""
                SELECT greatest(0,extract(epoch FROM (statement_timestamp()-max(created_at)))::bigint)
                FROM outbound.outbound_order WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id HAVING count(*)>0
                ""","seconds",86400,false)),
            Map.entry("SHIPMENT_DELIVERY_FRESHNESS",new Spec("""
                SELECT greatest(0,extract(epoch FROM (statement_timestamp()-max(d.confirmed_at)))::bigint)
                FROM event.outbox_delivery d JOIN event.outbox_event e ON e.id=d.event_id
                WHERE d.tenant_id=:tenant_id AND d.warehouse_id=:warehouse_id AND d.confirmed_at IS NOT NULL
                    AND e.event_type='shipment.confirmed' HAVING count(*)>0
                ""","seconds",86400,false)),
            Map.entry("INDEX_CATALOG_VALIDITY",new Spec("""
                SELECT count(*) FROM pg_catalog.pg_index i JOIN pg_catalog.pg_class c ON c.oid=i.indrelid
                JOIN pg_catalog.pg_namespace n ON n.oid=c.relnamespace
                WHERE n.nspname IN ('scheduler','integration','monitoring','event','inventory','outbound','shipping')
                  AND (NOT i.indisvalid OR NOT i.indisready)
                ""","invalid",0,false)),
            Map.entry("APP_READINESS",new Spec(null,"boolean",1,true)),
            Map.entry("VM_CPU",new Spec(null,"percent",90,false)),
            Map.entry("JVM_HEAP",new Spec(null,"percent",90,false)),
            Map.entry("DISK_FREE",new Spec(null,"bytes",500_000_000,true)));

    private final OpsDatabase db;
    private final ApplicationAvailability availability;

    WarehouseHealth(OpsDatabase db,ApplicationAvailability availability) {
        this.db=db;this.availability=availability;
    }

    @Override
    public String type() { return "HEALTH_CHECK"; }

    @Override
    public void validate(JsonNode parameters) { JobHandlers.emptyParameters(parameters); }

    @Override
    @Transactional
    public long run(Work work) throws InterruptedException {
        var scope=work.scope();
        db.rows("SELECT set_config('statement_timeout','3000',true)",scope,Map.of());
        long measured=0;
        for (var entry:CHECKS.entrySet()) {
            if (Thread.interrupted()) throw new InterruptedException();
            var definition=db.optional("""
                    INSERT INTO monitoring.health_check(tenant_id,warehouse_id,check_code)
                    VALUES (:tenant_id,:warehouse_id,:code) ON CONFLICT (tenant_id,warehouse_id,check_code) DO NOTHING
                    RETURNING id,threshold_value,enabled
                    """,scope,v("code",entry.getKey()));
            if (definition==null) definition=db.one("""
                    SELECT id,threshold_value,enabled FROM monitoring.health_check
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND check_code=:code
                    """,scope,v("code",entry.getKey()),"Registered health check");
            if (Boolean.FALSE.equals(definition.get("enabled"))) continue;
            var spec=entry.getValue();
            long threshold=definition.get("threshold_value")!=null
                    ?number(definition,"threshold_value"):spec.threshold();
            var value=sample(scope,entry.getKey(),spec);
            String status=value==null?"UNKNOWN":
                    (spec.minimum()?value>=threshold:value<=threshold)?"PASS":"FAIL";
            db.insert("monitoring.health_result",scope,v("execution_id",work.executionId(),"check_id",definition.get("id"),
                    "check_code",entry.getKey(),"status",status,"measured_value",value==null?null:BigDecimal.valueOf(value),
                    "unit",spec.unit(),"correlation_id",work.correlation()));
            measured++;
        }
        return measured;
    }

    @Transactional
    public Map<String,Object> define(long tenant,long warehouse,String expected,Definition input) {
        var scope=db.scope(tenant,warehouse,"console.job.manage");
        db.lock(scope);
        if (!CHECKS.containsKey(input.code())) throw invalid("Choose a registered warehouse health check.");
        var previous=db.optional("""
                SELECT * FROM monitoring.health_check WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND check_code=:code
                """,scope,v("code",input.code()));
        match(expected,previous==null?0:number(previous,"version"));
        var values=v("threshold_value",input.threshold(),"enabled",input.enabled());
        Map<String,Object> changed;
        if (previous==null) {
            values.put("check_code",input.code());
            changed=db.insert("monitoring.health_check",scope,values);
        } else changed=db.revise("monitoring.health_check",scope,previous,values);
        db.audit("CONFIGURE","warehouse_health_check",scope,previous,changed);
        return present(changed);
    }

    private Long sample(Scope scope,String name,Spec spec) {
        if (spec.query()!=null) {
            var row=db.optional("SELECT reading.* FROM ("+spec.query()+") AS reading(value)",scope,Map.of());
            return row==null || row.get("value")==null?null:number(row,"value");
        }
        return switch (name) {
            case "APP_READINESS" -> availability.getReadinessState()==ReadinessState.ACCEPTING_TRAFFIC?1L:0L;
            case "JVM_HEAP" -> {
                var heap=ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
                yield heap.getMax()>0?100*heap.getUsed()/heap.getMax():null;
            }
            case "VM_CPU" -> {
                var bean=ManagementFactory.getOperatingSystemMXBean();
                double value=bean instanceof com.sun.management.OperatingSystemMXBean platform?platform.getProcessCpuLoad():-1;
                yield value>=0?Math.round(value*100):null;
            }
            case "DISK_FREE" -> diskFree();
            default -> null;
        };
    }

    private static Long diskFree() {
        try {
            return Files.getFileStore(Path.of(".").toAbsolutePath()).getUsableSpace();
        } catch (java.io.IOException | SecurityException unavailable) {
            return null;
        }
    }
}
