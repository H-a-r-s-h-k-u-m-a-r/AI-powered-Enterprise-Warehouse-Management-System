package com.warehouseos.execution;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("local")
@RequestMapping(ExecutionData.ROOT + "/staging")
class StagingController {
    private final StagingExecution staging;

    StagingController(StagingExecution staging) {
        this.staging = staging;
    }

    @PostMapping
    JsonNode assign(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="If-Match", required=false) String version, @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody StagingExecution.Assignment input) {
        return staging.assign(tenant, warehouse, version, key, input);
    }

    @PostMapping("/{id}/confirm")
    JsonNode confirm(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String version, @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody StagingExecution.Scan input) {
        return staging.confirm(tenant, warehouse, id, version, key, input);
    }

    @PostMapping("/{id}/cancel")
    JsonNode cancel(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String version, @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody PackingExecution.Reason input) {
        return staging.cancel(tenant, warehouse, id, version, key, input);
    }
}
