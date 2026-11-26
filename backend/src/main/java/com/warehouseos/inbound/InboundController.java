package com.warehouseos.inbound;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;

@RestController
@Profile("local")
@RequestMapping(InboundController.ROOT)
class InboundController {
    static final String ROOT = "/api/v1/inbound/tenants/{tenant}/warehouses/{warehouse}";
    private final InboundPolicy policy;
    private final InboundRead reads;

    InboundController(InboundPolicy policy, InboundRead reads) {
        this.policy = policy;
        this.reads = reads;
    }

    @GetMapping("/{resource}")
    public ResultPage<Map<String, Object>> list(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable String resource, @Valid @ModelAttribute CatalogPagination page,
            @RequestParam(required = false) @Size(max = 100) String q,
            @RequestParam(required = false) @Size(max = 40) String status,
            @RequestParam(defaultValue = "120") @Min(1) @Max(43200) int idleMinutes) {
        return reads.list(tenant, warehouse, resource, page.toPageRequest(), q, status, idleMinutes);
    }

    @GetMapping("/policy")
    public ResponseEntity<Map<String, Object>> policy(@PathVariable @Positive long tenant,
            @PathVariable @Positive long warehouse) {
        return revision(policy.read(tenant, warehouse), "revision");
    }

    @PutMapping("/policy")
    public ResponseEntity<Map<String, Object>> revise(@PathVariable @Positive long tenant,
            @PathVariable @Positive long warehouse, @RequestHeader(value = "If-Match", required = false) String match,
            @Valid @RequestBody InboundPolicy.Write input) {
        return revision(policy.revise(tenant, warehouse, match, input), "revision");
    }

    @PutMapping("/location-profiles/{location}")
    public ResponseEntity<Map<String, Object>> location(@PathVariable @Positive long tenant,
            @PathVariable @Positive long warehouse, @PathVariable @Positive long location,
            @RequestHeader(value = "If-Match", required = false) String match,
            @Valid @RequestBody InboundPolicy.LocationWrite input) {
        return revision(policy.location(tenant, warehouse, location, match, input), "version");
    }

    static ResponseEntity<Map<String, Object>> revision(Map<String, Object> row, String column) {
        return ResponseEntity.ok().eTag((String) row.get(column)).body(row);
    }
}
