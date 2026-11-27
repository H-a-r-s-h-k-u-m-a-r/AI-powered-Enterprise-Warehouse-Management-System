package com.warehouseos.execution;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("local")
@RequestMapping(ExecutionData.ROOT)
class PickingController {
    private final PickExecution picking;
    private final ExecutionLocations locations;
    private final ShortPickExecution discrepancies;

    PickingController(PickExecution picking, ExecutionLocations locations, ShortPickExecution discrepancies) {
        this.picking = picking;
        this.locations = locations;
        this.discrepancies = discrepancies;
    }

    @PutMapping("/locations/{id}")
    ResponseEntity<Map<String, Object>> location(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value="If-Match", required=false) String version,
            @Valid @RequestBody ExecutionLocations.Location input) {
        return ExecutionTaskController.response(locations.configure(tenant, warehouse, id, version, input));
    }

    @PostMapping("/pick-containers")
    JsonNode container(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key", required=false) String key, @Valid @RequestBody PickExecution.Container input) {
        return picking.container(tenant, warehouse, key, input);
    }

    @PostMapping("/tasks/{id}/pick")
    JsonNode confirm(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String version, @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody PickExecution.Scan input) {
        return picking.confirm(tenant, warehouse, id, version, key, input);
    }

    @PostMapping("/pick-confirmations/{id}/reverse")
    JsonNode reverse(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String version, @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody PickExecution.Reverse input) {
        return picking.reverse(tenant, warehouse, id, version, key, input);
    }

    @PostMapping("/tasks/{id}/short")
    JsonNode report(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String version, @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody ShortPickExecution.Report input) {
        return discrepancies.report(tenant, warehouse, id, version, key, input);
    }

    @PostMapping("/short-picks/{id}/resolve")
    JsonNode resolve(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String version, @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody ShortPickExecution.Resolution input) {
        return discrepancies.resolve(tenant, warehouse, id, version, key, input);
    }
}
