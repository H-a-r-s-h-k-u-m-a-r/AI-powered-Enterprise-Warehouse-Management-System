package com.warehouseos.outbound;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("local")
@RequestMapping(OutboundController.ROOT)
class OutboundLifecycleController {
    private final OutboundLifecycle lifecycle;

    OutboundLifecycleController(OutboundLifecycle lifecycle) { this.lifecycle = lifecycle; }

    @PostMapping("/orders/{id}/hold")
    ResponseEntity<Map<String,Object>> holds(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody OutboundLifecycle.Reason input) {
        return OutboundController.response(lifecycle.hold(tenant,warehouse,id,version,input));
    }

    @PostMapping("/holds/{id}/release")
    ResponseEntity<Map<String,Object>> release(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody OutboundLifecycle.Notes input) {
        return OutboundController.response(lifecycle.release(tenant,warehouse,id,version,input));
    }

    @PostMapping("/orders/{id}/cancel")
    JsonNode cancel(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @RequestHeader(value="Idempotency-Key",required=false) String key,
            @Valid @RequestBody OutboundLifecycle.Cancel input) {
        return lifecycle.cancel(tenant,warehouse,id,version,key,input);
    }

    @PostMapping("/orders/{id}/split")
    JsonNode split(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @RequestHeader(value="Idempotency-Key",required=false) String key,
            @Valid @RequestBody OutboundLifecycle.Split input) {
        return lifecycle.split(tenant,warehouse,id,version,key,input);
    }

    @PostMapping("/orders/{id}/backorder")
    ResponseEntity<Map<String,Object>> backorder(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody OutboundLifecycle.Defer input) {
        return OutboundController.response(lifecycle.defer(tenant,warehouse,id,version,input));
    }

    @PostMapping("/backorders/{id}/reopen")
    ResponseEntity<Map<String,Object>> reopen(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody OutboundLifecycle.Notes input) {
        return OutboundController.response(lifecycle.reopen(tenant,warehouse,id,version,input));
    }

    @PostMapping("/orders/{id}/exceptions")
    ResponseEntity<Map<String,Object>> openException(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody OutboundLifecycle.ExceptionInput input) {
        return OutboundController.response(lifecycle.exception(tenant,warehouse,id,version,input));
    }

    @PostMapping("/exceptions/{id}/resolve")
    ResponseEntity<Map<String,Object>> resolveException(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody OutboundLifecycle.Notes input) {
        return OutboundController.response(lifecycle.resolve(tenant,warehouse,id,version,input));
    }
}
