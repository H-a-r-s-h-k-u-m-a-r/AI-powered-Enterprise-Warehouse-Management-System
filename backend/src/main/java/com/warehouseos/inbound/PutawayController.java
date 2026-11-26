package com.warehouseos.inbound;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("local")
@RequestMapping(InboundController.ROOT)
class PutawayController {
    private final DirectedPutaway putaway;

    PutawayController(DirectedPutaway putaway) {
        this.putaway = putaway;
    }

    @PostMapping("/putaway-requests")
    Map<String, Object> plan(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody DirectedPutaway.Plan input) {
        return putaway.plan(tenant, warehouse, input);
    }

    @PostMapping("/putaway-tasks/{id}/{action:assign|start|confirm|cancel|exception}")
    ResponseEntity<Map<String, Object>> task(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @PathVariable String action,
            @RequestHeader(value = "If-Match", required = false) String expected,
            @Valid @RequestBody(required = false) DirectedPutaway.Command input) {
        return InboundController.revision(putaway.task(tenant, warehouse, id, expected, action, input), "version");
    }

    @PostMapping("/putaway-strategies")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> strategy(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody DirectedPutaway.Strategy input) {
        return putaway.strategy(tenant, warehouse, input);
    }

    @PostMapping("/putaway-strategies/{id}/deactivate")
    ResponseEntity<Map<String, Object>> deactivate(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value = "If-Match", required = false) String expected) {
        return InboundController.revision(putaway.deactivate(tenant, warehouse, id, expected), "version");
    }
}
