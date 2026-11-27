package com.warehouseos.execution;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("local")
@RequestMapping(ExecutionData.ROOT + "/replenishment")
class ReplenishmentController {
    private final ReplenishmentExecution operations;

    ReplenishmentController(ReplenishmentExecution operations) {
        this.operations = operations;
    }

    @PostMapping
    JsonNode plan(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="If-Match", required=false) String version,
            @RequestHeader(value="Idempotency-Key", required=false) String key, @Valid @RequestBody ReplenishmentExecution.Plan input) {
        return operations.plan(tenant, warehouse, version, key, input);
    }

    @PostMapping("/{id}/confirm")
    JsonNode confirm(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String version,
            @RequestHeader(value="Idempotency-Key", required=false) String key, @Valid @RequestBody ReplenishmentExecution.Scan input) {
        return operations.confirm(tenant, warehouse, id, version, key, input);
    }

    @PostMapping("/{id}/cancel")
    JsonNode cancel(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String version,
            @RequestHeader(value="Idempotency-Key", required=false) String key, @Valid @RequestBody ReplenishmentExecution.Reason input) {
        return operations.cancel(tenant, warehouse, id, version, key, input);
    }
}
