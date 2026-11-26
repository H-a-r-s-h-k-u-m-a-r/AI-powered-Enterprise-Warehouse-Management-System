package com.warehouseos.inventory;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("local")
@RequestMapping(InventoryController.ROOT)
class CorrectionsController {
    private final InventoryCorrections corrections;

    CorrectionsController(InventoryCorrections corrections) {
        this.corrections = corrections;
    }

    @PostMapping("/adjustments")
    JsonNode request(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody InventoryCorrections.Adjustment input) {
        return corrections.request(tenant, warehouse, key, input);
    }

    @PostMapping("/adjustments/{id}/{action:approve|reject}")
    Map<String, Object> decide(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @PathVariable String action,
            @RequestHeader(value="If-Match", required=false) String expected) {
        return corrections.decide(tenant, warehouse, id, expected, "approve".equals(action));
    }

    @PostMapping("/adjustments/{id}/execute")
    JsonNode execute(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String expected,
            @RequestHeader(value="Idempotency-Key", required=false) String key) {
        return corrections.execute(tenant, warehouse, id, expected, key);
    }

    @PostMapping("/holds")
    JsonNode hold(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key", required=false) String key, @Valid @RequestBody InventoryCorrections.Hold input) {
        return corrections.hold(tenant, warehouse, key, input);
    }

    @PostMapping("/holds/{id}/release")
    Map<String, Object> release(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String expected) {
        return corrections.release(tenant, warehouse, id, expected);
    }
}
