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
class MovementsController {
    private final InventoryMovements movements;

    MovementsController(InventoryMovements movements) {
        this.movements = movements;
    }

    @PostMapping("/movements")
    JsonNode plan(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key",required=false) String key, @Valid @RequestBody InventoryMovements.Plan input) {
        return movements.plan(tenant, warehouse, key, input);
    }

    @PostMapping("/movements/{id}/{action:start|confirm|cancel|exception}")
    Map<String, Object> action(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @PathVariable String action,
            @RequestHeader(value="If-Match",required=false) String expected,
            @Valid @RequestBody(required=false) InventoryMovements.Scan input) {
        return movements.action(tenant, warehouse, id, expected, action, input);
    }

    @PostMapping("/transfers")
    Map<String, Object> transfer(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody InventoryMovements.Transfer input) {
        return movements.transfer(tenant, warehouse, input);
    }
}
