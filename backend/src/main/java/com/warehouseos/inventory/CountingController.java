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
class CountingController {
    private final InventoryCounting counts;

    CountingController(InventoryCounting counts) { this.counts = counts; }

    @PostMapping("/count-plans")
    Map<String, Object> plan(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody InventoryCounting.Plan input) {
        return counts.create(tenant, warehouse, input);
    }

    @PostMapping("/count-plans/{id}/{action:open|complete|cancel}")
    Map<String, Object> action(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @PathVariable String action,
            @RequestHeader(value="If-Match",required=false) String expected) {
        return counts.action(tenant, warehouse, id, expected, action);
    }

    @PostMapping("/count-tasks/{id}/start")
    Map<String, Object> start(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value="If-Match",required=false) String expected) {
        return counts.start(tenant, warehouse, id, expected);
    }

    @PostMapping("/count-tasks/{id}/submit")
    JsonNode submit(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match",required=false) String expected, @RequestHeader(value="Idempotency-Key",required=false) String key,
            @Valid @RequestBody InventoryCounting.Count input) {
        return counts.submit(tenant, warehouse, id, expected, key, input);
    }

    @PostMapping("/count-variances/{id}/{action:approve|recount}")
    Map<String, Object> review(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @PathVariable String action, @RequestHeader(value="If-Match",required=false) String expected,
            @Valid @RequestBody(required=false) InventoryCounting.Approval input) {
        return counts.review(tenant, warehouse, id, expected, "recount".equals(action), input);
    }
}
