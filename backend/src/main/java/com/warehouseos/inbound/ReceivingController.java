package com.warehouseos.inbound;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("local")
@RequestMapping(InboundController.ROOT)
class ReceivingController {
    private final ReceivingEngine receiving;

    ReceivingController(ReceivingEngine receiving) {
        this.receiving = receiving;
    }

    @PostMapping("/receipts")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> open(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody ReceivingEngine.Receipt input) {
        return receiving.open(tenant, warehouse, input);
    }

    @PostMapping("/receipts/{id}/scan")
    JsonNode scan(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody ReceivingEngine.Scan input) {
        return receiving.scan(tenant, warehouse, id, key, input);
    }

    @PostMapping("/receipts/{id}/complete")
    ResponseEntity<Map<String, Object>> complete(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value = "If-Match", required = false) String expected) {
        return InboundController.revision(receiving.complete(tenant, warehouse, id, expected), "version");
    }
}
