package com.warehouseos.outbound;

import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("local")
@RequestMapping(OutboundController.ROOT)
class OutboundPlanningController {
    record Selection(@NotEmpty @Size(max=100) List<@NotNull @Positive Long> orderIds) {}
    private final OutboundPolicy policy;
    private final OutboundEligibility eligibility;
    private final OutboundRead reads;

    OutboundPlanningController(OutboundPolicy policy,OutboundEligibility eligibility,OutboundRead reads) {
        this.policy=policy; this.eligibility=eligibility; this.reads=reads;
    }

    @GetMapping("/policy")
    ResponseEntity<Map<String,Object>> policy(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse) {
        return revision(policy.read(tenant,warehouse));
    }

    @PutMapping("/policy")
    ResponseEntity<Map<String,Object>> configure(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(value="If-Match",required=false) String expected,@Valid @RequestBody OutboundPolicy.Settings input) {
        return revision(policy.write(tenant,warehouse,expected,input));
    }

    @PostMapping("/eligibility")
    List<Map<String,Object>> evaluate(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @Valid @RequestBody Selection selection) {
        return eligibility.evaluate(tenant,warehouse,selection.orderIds());
    }

    @PostMapping("/selection-summary")
    Map<String,Object> select(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @Valid @RequestBody Selection selection) {
        return reads.selection(tenant,warehouse,selection.orderIds());
    }

    private static ResponseEntity<Map<String,Object>> revision(Map<String,Object> row) {
        return ResponseEntity.ok().eTag(row.get("revision").toString()).body(row);
    }
}
