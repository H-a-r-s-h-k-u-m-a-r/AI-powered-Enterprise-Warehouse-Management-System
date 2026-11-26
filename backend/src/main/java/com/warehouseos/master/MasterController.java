package com.warehouseos.master;

import java.net.URI;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import org.springframework.context.annotation.Profile;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;

@RestController
@Profile("local")
@RequestMapping("/api/v1/master/tenants/{tenantId}")
class MasterController {
    private static final String ROOT = "/{resource}";
    private static final String ITEM = "/items/{itemId}/{resource}";
    private static final String WAREHOUSE = "/items/{itemId}/warehouses/{warehouseId}/{resource}";
    private final MasterService service;
    private final MasterQualityService quality;

    MasterController(MasterService service, MasterQualityService quality) {
        this.service = service;
        this.quality = quality;
    }

    @GetMapping("/items/{id}/quality")
    public MasterQualityService.Report quality(@PathVariable @Positive long tenantId, @PathVariable @Positive long id,
            @RequestParam(required = false) @Positive Long warehouseContext) {
        return quality.report(tenantId, id, warehouseContext);
    }

    @GetMapping({ROOT, ITEM, WAREHOUSE})
    public ResultPage<MasterResponse> list(@PathVariable @Positive long tenantId, @PathVariable String resource,
            @PathVariable(required = false) @Positive Long itemId,
            @PathVariable(required = false) @Positive Long warehouseId,
            @Valid @ModelAttribute CatalogPagination pagination,
            @RequestParam(required = false) @Size(max = 100) String q,
            @RequestParam(required = false) @Pattern(regexp = "ACTIVE|INACTIVE") String status,
            @RequestParam(defaultValue = "id") @Size(max = 40) String sort,
            @RequestParam(defaultValue = "asc") @Pattern(regexp = "asc|desc") String direction,
            @RequestParam(required = false) @Positive Long warehouseContext) {
        var key = new MasterKey(tenantId, itemId, warehouseId);
        return service.list(resource(resource, key), key,
                pagination.toPageRequest(), q, status, sort, direction.equals("desc"), warehouseContext);
    }

    @GetMapping({ROOT + "/{id}", ITEM + "/{id}", WAREHOUSE + "/{id}"})
    public ResponseEntity<MasterResponse> get(@PathVariable @Positive long tenantId, @PathVariable String resource,
            @PathVariable(required = false) @Positive Long itemId,
            @PathVariable(required = false) @Positive Long warehouseId,
            @PathVariable @Positive long id, @RequestParam(required = false) @Positive Long warehouseContext) {
        var key = new MasterKey(tenantId, itemId, warehouseId);
        var record = service.get(resource(resource, key), key, id, warehouseContext);
        return ResponseEntity.ok().eTag(record.version()).body(record);
    }

    @PostMapping({ROOT, ITEM, WAREHOUSE})
    public ResponseEntity<MasterResponse> create(@PathVariable @Positive long tenantId, @PathVariable String resource,
            @PathVariable(required = false) @Positive Long itemId,
            @PathVariable(required = false) @Positive Long warehouseId,
            @Valid @RequestBody MasterWrite input) {
        var key = new MasterKey(tenantId, itemId, warehouseId);
        var record = service.create(resource(resource, key), key, input);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri().path("/{id}").buildAndExpand(record.id()).toUri();
        return ResponseEntity.created(location).eTag(record.version()).body(record);
    }

    @PutMapping({ROOT + "/{id}", ITEM + "/{id}", WAREHOUSE + "/{id}"})
    public ResponseEntity<MasterResponse> update(@PathVariable @Positive long tenantId, @PathVariable String resource,
            @PathVariable(required = false) @Positive Long itemId,
            @PathVariable(required = false) @Positive Long warehouseId,
            @PathVariable @Positive long id, @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody MasterWrite input) {
        var key = new MasterKey(tenantId, itemId, warehouseId);
        var record = service.change(resource(resource, key), key, id, ifMatch, input);
        return ResponseEntity.ok().eTag(record.version()).body(record);
    }

    @DeleteMapping({ROOT + "/{id}", ITEM + "/{id}", WAREHOUSE + "/{id}"})
    public ResponseEntity<Void> deactivate(@PathVariable @Positive long tenantId, @PathVariable String resource,
            @PathVariable(required = false) @Positive Long itemId,
            @PathVariable(required = false) @Positive Long warehouseId,
            @PathVariable @Positive long id, @RequestHeader(value = "If-Match", required = false) String ifMatch) {
        var key = new MasterKey(tenantId, itemId, warehouseId);
        var record = service.change(resource(resource, key), key, id, ifMatch, null);
        return ResponseEntity.noContent().eTag(record.version()).build();
    }

    private static MasterResource resource(String path, MasterKey key) {
        var scope = key.warehouseId() != null ? MasterResource.Scope.WAREHOUSE
                : key.itemId() != null ? MasterResource.Scope.ITEM : MasterResource.Scope.TENANT;
        return MasterResource.find(path, scope);
    }

    @ExceptionHandler(ErrorResponseException.class)
    ProblemDetail invalid(ErrorResponseException exception) {
        return exception.getBody();
    }
}
