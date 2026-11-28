package com.warehouseos.operations;

import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.inbound.OpsDatabase;
import static java.util.Map.entry;
import static com.warehouseos.operations.OperatingReads.Resource;

@RestController
@Profile("local")
@RequestMapping("/api/v1/console/tenants/{tenant}/warehouses/{warehouse}")
class ConsoleRead {
    private static final String READ="console.read", HEALTH="console.health.read";
    private static final Map<String,Resource> RESOURCES=Map.ofEntries(
            entry("dashboard",new Resource("""
                (SELECT min(id) AS id,tenant_id,warehouse_id,status,count(*) AS execution_count
                FROM scheduler.job_execution GROUP BY tenant_id,warehouse_id,status)
                """,READ,"status")),
            entry("jobs",new Resource("""
                (SELECT j.id,j.tenant_id,j.warehouse_id,j.code,j.handler,j.group_id,g.name AS group_name,
                    j.host_id,h.code AS host_code,j.parameters::text AS parameters,j.enabled,j.held,j.priority,j.timeout_seconds,
                    j.grace_seconds,j.max_attempts,j.version,j.created_at
                FROM scheduler.job_definition j LEFT JOIN scheduler.job_group g ON g.id=j.group_id
                    LEFT JOIN scheduler.execution_host h ON h.id=j.host_id)
                """,READ,"code,handler,group_name,host_code",Map.of("parent","group_id"))),
            entry("groups",new Resource("scheduler.job_group",READ,"code,name")),
            entry("hosts",new Resource("""
                (SELECT h.id,h.tenant_id,h.warehouse_id,h.code,h.environment,h.application,array_to_string(h.capabilities,', ') AS capabilities,
                    h.heartbeat_at,h.enabled,h.version,
                    CASE WHEN NOT h.enabled OR h.heartbeat_at IS NULL THEN 'OFFLINE'
                        WHEN h.heartbeat_at<statement_timestamp()-interval '30 seconds' THEN 'STALE' ELSE 'ONLINE' END AS status,
                    (SELECT count(*) FROM scheduler.job_execution e WHERE e.host_id=h.id AND e.status IN ('RUNNING','CANCEL_REQUESTED')) AS active_jobs
                FROM scheduler.execution_host h)
                """,READ,"code,environment,application,status",Map.of("status","status"))),
            entry("schedules",new Resource("""
                (SELECT s.*,j.code AS job_code FROM scheduler.job_schedule s JOIN scheduler.job_definition j ON j.id=s.job_id)
                """,READ,"job_code,kind,time_zone,misfire",Map.of("parent","job_id"))),
            entry("dependencies",new Resource("""
                (SELECT d.*,j.code AS job_code,p.code AS prerequisite_code FROM scheduler.job_dependency d
                JOIN scheduler.job_definition j ON j.id=d.job_id JOIN scheduler.job_definition p ON p.id=d.prerequisite_id)
                """,READ,"job_code,prerequisite_code",Map.of("parent","job_id"))),
            entry("maintenance",new Resource("scheduler.maintenance_window",READ,"reason",Map.of("parent","group_id"))),
            entry("executions",new Resource("""
                (SELECT e.id,e.tenant_id,e.warehouse_id,e.job_id,j.code AS job_code,e.schedule_id,e.requested_by,e.correlation_id,
                    e.status,e.handler,e.host_id,e.scheduled_at,e.available_at,e.grace_at,e.started_at,e.completed_at,
                    e.lease_until,e.deadline_at,e.result_code,e.result_count,e.version,e.created_at
                FROM scheduler.job_execution e JOIN scheduler.job_definition j ON j.id=e.job_id)
                """,READ,"job_code,status,handler,result_code,correlation_id",Map.of("parent","job_id","status","status",
                    "correlation","correlation_id","from","created_at","through","created_at"))),
            entry("attempts",new Resource("scheduler.job_attempt",READ,"status,result_code",Map.of("parent","execution_id","status","status"))),
            entry("health-checks",new Resource("monitoring.health_check",HEALTH,"check_code")),
            entry("health-results",new Resource("monitoring.health_result",HEALTH,"check_code,status,correlation_id",
                    Map.of("status","status","correlation","correlation_id","parent","check_id"))),
            entry("alerts",new Resource("monitoring.alert",READ,"code,severity,status,correlation_id",
                    Map.of("status","status","correlation","correlation_id"))),
            entry("alert-history",new Resource("monitoring.alert_history",READ,"action,correlation_id",Map.of("parent","alert_id"))),
            entry("diagnostics",new Resource("monitoring.operational_finding",HEALTH,"code,reference_type,correlation_id",Map.of("status","code"))),
            entry("archived-logs",new Resource("monitoring.operational_log_archive",READ,"service,severity,code,correlation_id",
                    Map.of("status","severity","from","created_at","through","created_at","correlation","correlation_id"))),
            entry("logs",new Resource("monitoring.operational_log",READ,"service,severity,code,correlation_id",
                    Map.of("status","severity","parent","execution_id","execution","execution_id","transaction","message_id",
                        "correlation","correlation_id","from","created_at","through","created_at","service","service")))
    );
    private final OperatingReads reads;
    private final OpsDatabase db;
    private final JobHandlers handlers;

    ConsoleRead(OperatingReads reads,OpsDatabase db,JobHandlers handlers) {
        this.reads=reads;this.db=db;this.handlers=handlers;
    }

    @GetMapping("/handler-types")
    ResultPage<Map<String,String>> handlers(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @ModelAttribute @Valid CatalogPagination pagination,@ModelAttribute @Valid OperatingReads.Query query) {
        db.scope(tenant,warehouse,READ);
        var page=pagination.toPageRequest();
        List<Map<String,String>> choices=handlers.types().stream()
                .filter(type->query.q()==null || type.toLowerCase(java.util.Locale.ROOT).contains(query.q().toLowerCase(java.util.Locale.ROOT)))
                .map(type->Map.of("id",type,"code",type)).toList();
        return ResultPage.of(choices.stream().skip(page.getOffset()).limit(page.getPageSize()).toList(),page,choices.size());
    }

    @GetMapping("/{resource}")
    ResultPage<Map<String,Object>> list(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable String resource,@ModelAttribute @Valid CatalogPagination pagination,@ModelAttribute @Valid OperatingReads.Query query) {
        return reads.list(OperatingReads.select(RESOURCES,resource),tenant,warehouse,pagination,query);
    }

    @GetMapping("/{resource}/{id}")
    Map<String,Object> detail(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable String resource,@PathVariable @Positive long id) {
        return reads.detail(OperatingReads.select(RESOURCES,resource),tenant,warehouse,id);
    }
}
