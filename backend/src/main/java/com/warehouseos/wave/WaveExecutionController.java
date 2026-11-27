package com.warehouseos.wave;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.conflict;

@RestController
@Profile("local")
@RequestMapping(WaveData.ROOT)
class WaveExecutionController {
    private final WaveExecution execution;
    private final WaveReleaseFailure failures;

    WaveExecutionController(WaveExecution execution,WaveReleaseFailure failures) { this.execution=execution;this.failures=failures; }

    @PostMapping("/waves/{id}/release")
    JsonNode release(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody WaveExecution.Release input) {
        try { return execution.release(tenant,warehouse,id,version,key,input); }
        catch (ResponseStatusException rejected) {
            if (rejected.getStatusCode().value()==409) failures.record(tenant,warehouse,id,version,key,input.planVersion(),rejected.getReason());
            throw rejected;
        } catch (DataIntegrityViolationException rejected) {
            String detail="An allocation constraint rejected release. Review the wave before retrying.";
            failures.record(tenant,warehouse,id,version,key,input.planVersion(),detail);
            throw conflict(detail);
        }
    }

    @PostMapping("/waves/{id}/cancel")
    JsonNode cancel(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody WaveExecution.Notes input) {
        return execution.cancel(tenant,warehouse,id,version,key,input);
    }

    @PostMapping("/waves/{id}/{action:hold|resume}")
    ResponseEntity<Map<String,Object>> hold(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@PathVariable String action,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody WaveExecution.Notes input) {
        return WavePlanningController.response(execution.hold(tenant,warehouse,id,version,input,"resume".equals(action)));
    }
}
