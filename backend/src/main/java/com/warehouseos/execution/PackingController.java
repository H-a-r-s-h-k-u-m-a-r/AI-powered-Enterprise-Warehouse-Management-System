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
class PackingController {
    private final PackingExecution packing;
    private final Cartonization cartonization;
    private final InternalLabels labels;

    PackingController(PackingExecution packing, Cartonization cartonization, InternalLabels labels) {
        this.packing = packing;
        this.cartonization = cartonization;
        this.labels = labels;
    }

    @PutMapping("/carton-types")
    ResponseEntity<Map<String,Object>> type(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="If-Match", required=false) String version, @Valid @RequestBody Cartonization.Type input) {
        return ExecutionTaskController.response(cartonization.type(tenant, warehouse, version, input));
    }

    @PutMapping("/packing-item-rules/{id}")
    ResponseEntity<Map<String,Object>> rule(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value="If-Match", required=false) String version,
            @Valid @RequestBody Cartonization.Rule input) {
        return ExecutionTaskController.response(cartonization.rule(tenant, warehouse, id, version, input));
    }

    @PostMapping("/packing-sessions")
    JsonNode start(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key", required=false) String key, @Valid @RequestBody PackingExecution.Session input) {
        return packing.start(tenant, warehouse, key, input);
    }

    @PostMapping("/packing-sessions/{id}/close")
    ResponseEntity<Map<String,Object>> close(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value="If-Match", required=false) String version) {
        return ExecutionTaskController.response(packing.finish(tenant, warehouse, id, version));
    }

    @PostMapping("/cartonization")
    Map<String,Object> preview(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody Cartonization.Preview input) {
        return cartonization.preview(tenant, warehouse, input);
    }

    @PostMapping("/cartons")
    JsonNode carton(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key", required=false) String key, @Valid @RequestBody PackingExecution.Carton input) {
        return packing.carton(tenant, warehouse, key, input);
    }

    @PostMapping("/cartons/{id}/pack")
    JsonNode pack(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String version, @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody PackingExecution.Scan input) {
        return packing.pack(tenant, warehouse, id, version, key, input);
    }

    @PostMapping("/cartons/{id}/contents/{content}/reverse")
    JsonNode reverse(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @PathVariable @Positive long content, @RequestHeader(value="If-Match", required=false) String version,
            @RequestHeader(value="Idempotency-Key", required=false) String key, @Valid @RequestBody PackingExecution.Reverse input) {
        return packing.reverse(tenant, warehouse, id, content, version, key, input);
    }

    @PostMapping("/cartons/{id}/seal")
    JsonNode seal(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String version, @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody PackingExecution.Seal input) {
        return packing.seal(tenant, warehouse, id, version, key, input);
    }

    @PostMapping("/cartons/{id}/reopen")
    JsonNode reopen(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String version, @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody PackingExecution.Reason input) {
        return packing.reopen(tenant, warehouse, id, version, key, input);
    }

    @PostMapping("/cartons/{id}/exception")
    Map<String,Object> exception(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="If-Match", required=false) String version, @Valid @RequestBody ExecutionTasks.Incident input) {
        return packing.incident(tenant, warehouse, id, version, input);
    }

    @PostMapping("/labels")
    JsonNode label(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key", required=false) String key, @Valid @RequestBody InternalLabels.Target input) {
        return labels.generate(tenant, warehouse, key, input);
    }

    @PostMapping("/labels/{id}/reprint")
    JsonNode reprint(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestHeader(value="Idempotency-Key", required=false) String key, @Valid @RequestBody PackingExecution.Reason input) {
        return labels.reprint(tenant, warehouse, id, key, input);
    }
}
