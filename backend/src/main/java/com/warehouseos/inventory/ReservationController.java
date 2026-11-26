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
class ReservationController {
    private final InventoryReservations reservations;

    ReservationController(InventoryReservations reservations) {
        this.reservations = reservations;
    }

    @PostMapping("/demands")
    Map<String, Object> demand(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody InventoryReservations.Demand input) {
        return reservations.demand(tenant, warehouse, input);
    }

    @PostMapping("/reservations")
    JsonNode reserve(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key", required=false) String key, @Valid @RequestBody InventoryReservations.Request input) {
        return reservations.reserve(tenant, warehouse, key, input);
    }

    @PostMapping("/reservations/{id}/consume")
    JsonNode consume(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String expected, @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody InventoryReservations.Consume input) {
        return reservations.consume(tenant, warehouse, id, expected, key, input);
    }

    @PostMapping("/reservations/{id}/{action:cancel|release|expire}")
    Map<String, Object> release(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @PathVariable String action, @RequestHeader(value="If-Match", required=false) String expected) {
        return reservations.release(tenant, warehouse, id, expected, action);
    }
}
