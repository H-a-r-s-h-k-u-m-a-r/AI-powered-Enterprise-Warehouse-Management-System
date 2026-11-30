package com.warehouseos.operations;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("local")
@RequestMapping("/api/v1/console/tenants/{tenant}/warehouses/{warehouse}")
class ConsoleController {
    private final JobCatalog jobs;
    private final WarehouseHealth health;
    private final OperationalAlerts alerts;
    private final OperationalRetention retention;

    ConsoleController(JobCatalog jobs,WarehouseHealth health,OperationalAlerts alerts,OperationalRetention retention) {
        this.jobs=jobs;this.health=health;this.alerts=alerts;this.retention=retention;
    }

    @PostMapping("/groups")
    Map<String,Object> group(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestBody @Valid JobCatalog.Group input) { return jobs.group(tenant,warehouse,input); }

    @PostMapping("/hosts")
    Map<String,Object> host(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestBody @Valid JobCatalog.Host input) { return jobs.host(tenant,warehouse,input); }

    @PostMapping("/hosts/{id}/{action:enable|disable}")
    Map<String,Object> hostState(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @PathVariable String action,@RequestHeader(value="If-Match",required=false) String expected,
            @RequestBody @Valid JobCatalog.Reason input) { return jobs.hostState(tenant,warehouse,id,expected,"enable".equals(action),input); }

    @PostMapping("/jobs")
    Map<String,Object> job(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestBody @Valid JobCatalog.Job input) { return jobs.job(tenant,warehouse,input); }

    @PostMapping("/schedules")
    Map<String,Object> schedule(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestBody @Valid JobCatalog.Schedule input) { return jobs.schedule(tenant,warehouse,null,null,input); }

    @PutMapping("/schedules/{id}")
    Map<String,Object> revisedSchedule(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String expected,
            @RequestBody @Valid JobCatalog.Schedule input) { return jobs.schedule(tenant,warehouse,id,expected,input); }

    @PostMapping("/dependencies")
    Map<String,Object> dependency(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestBody @Valid JobCatalog.Dependency input) { return jobs.dependency(tenant,warehouse,input); }

    @PostMapping("/maintenance")
    Map<String,Object> maintenance(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestBody @Valid JobCatalog.Window input) { return jobs.maintenance(tenant,warehouse,input); }

    @PostMapping("/{resource:dependencies|maintenance}/{id}/deactivate")
    Map<String,Object> deactivate(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable String resource,@PathVariable @Positive long id,
            @RequestHeader(value="If-Match",required=false) String expected,
            @RequestBody @Valid JobCatalog.Reason reason) { return jobs.deactivate(tenant,warehouse,resource,id,expected,reason); }

    @PostMapping("/jobs/{id}/{action:hold|resume|enable|disable}")
    Map<String,Object> state(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@PathVariable String action,
            @RequestHeader(value="If-Match",required=false) String expected,
            @RequestBody @Valid JobCatalog.Reason reason) { return jobs.state(tenant,warehouse,id,expected,action,reason); }

    @PostMapping("/jobs/{id}/run")
    JsonNode run(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestHeader(value="If-Match",required=false) String expected,
            @RequestHeader(value="Idempotency-Key",required=false) String key,
            @RequestBody @Valid JobCatalog.Reason reason) { return jobs.run(tenant,warehouse,id,expected,key,reason); }

    @PostMapping("/executions/{id}/{action:retry|cancel}")
    Map<String,Object> recovery(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@PathVariable String action,
            @RequestHeader(value="If-Match",required=false) String expected,
            @RequestBody @Valid JobCatalog.Reason reason) { return jobs.recovery(tenant,warehouse,id,expected,reason,"retry".equals(action)); }

    @PutMapping("/health-checks")
    Map<String,Object> healthCheck(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(value="If-Match",required=false) String expected,
            @RequestBody @Valid WarehouseHealth.Definition definition) { return health.define(tenant,warehouse,expected,definition); }

    @GetMapping("/retention-preview")
    Map<String,Object> retentionPreview(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestParam(required=false) @Min(30) @Max(3650) Integer days) { return retention.preview(tenant,warehouse,days); }

    @PostMapping("/alerts/{id}/{action:acknowledge|resolve}")
    Map<String,Object> alert(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@PathVariable String action,@RequestHeader(value="If-Match",required=false) String expected,
            @RequestBody @Valid JobCatalog.Reason reason) { return alerts.transition(tenant,warehouse,id,expected,"resolve".equals(action),reason); }
}
