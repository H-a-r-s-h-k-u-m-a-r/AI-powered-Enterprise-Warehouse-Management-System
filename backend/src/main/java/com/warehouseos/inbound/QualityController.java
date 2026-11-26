package com.warehouseos.inbound;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("local")
@RequestMapping(InboundController.ROOT)
class QualityController {
    private final InboundQuality quality;

    QualityController(InboundQuality quality) {
        this.quality = quality;
    }

    @PostMapping("/inspections/{id}/resolve")
    ResponseEntity<Map<String, Object>> inspect(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value = "If-Match", required = false) String expected,
            @Valid @RequestBody InboundQuality.Result input) {
        return InboundController.revision(quality.inspect(tenant, warehouse, id, expected, input), "version");
    }

    @PostMapping("/receipt-exceptions/{id}/resolve")
    ResponseEntity<Map<String, Object>> resolve(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value = "If-Match", required = false) String expected,
            @Valid @RequestBody InboundQuality.Resolution input) {
        return InboundController.revision(quality.resolve(tenant, warehouse, id, expected, input), "version");
    }
}
