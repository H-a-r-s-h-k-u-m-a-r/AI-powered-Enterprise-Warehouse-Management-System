package com.warehouseos.inventory;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;

@RestController
@Profile("local")
@RequestMapping(InventoryController.ROOT)
class InventoryController {
    static final String ROOT = "/api/v1/inventory/tenants/{tenant}/warehouses/{warehouse}";

    private final InventoryRead read;
    private final InventoryPolicy policy;

    InventoryController(InventoryRead read, InventoryPolicy policy) {
        this.read = read;
        this.policy = policy;
    }

    @GetMapping("/{resource}")
    ResultPage<Map<String, Object>> list(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable String resource, @Valid @ModelAttribute CatalogPagination pagination,
            @RequestParam(required = false) @Size(max = 100) String q, @RequestParam(required = false) @Size(max = 40) String status,
            @RequestParam(required = false) @Positive Long parent) {
        return read.list(tenant, warehouse, resource, pagination.toPageRequest(), q, status, parent);
    }

    @GetMapping("/{resource}/{id}")
    Map<String, Object> get(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable String resource, @PathVariable @Positive long id) {
        return read.detail(tenant, warehouse, resource, id);
    }

    @GetMapping("/policy")
    ResponseEntity<Map<String, Object>> policy(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse) {
        return revision(policy.read(tenant, warehouse), "revision");
    }

    @PutMapping("/policy")
    ResponseEntity<Map<String, Object>> policy(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value = "If-Match", required = false) String expected, @Valid @RequestBody InventoryPolicy.Settings input) {
        return revision(policy.write(tenant, warehouse, expected, input), "revision");
    }

    static ResponseEntity<Map<String, Object>> revision(Map<String, Object> row, String field) {
        return ResponseEntity.ok().eTag(String.valueOf(row.get(field))).body(row);
    }
}
