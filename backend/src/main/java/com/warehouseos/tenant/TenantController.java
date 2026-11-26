package com.warehouseos.tenant;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.warehouseos.foundation.CatalogItem;
import com.warehouseos.foundation.CatalogPage;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.CatalogWrite;

@RestController
@Profile("local")
@RequestMapping("/api/v1")
public class TenantController {

    private final TenantDirectory directory;

    TenantController(TenantDirectory directory) {
        this.directory = directory;
    }

    @GetMapping("/tenants")
    CatalogPage listTenants(@Valid @ModelAttribute CatalogPagination pagination) {
        return directory.listTenants(pagination);
    }

    @GetMapping("/tenants/{id}")
    ResponseEntity<CatalogItem> getTenant(@PathVariable @Positive long id) {
        return directory.getTenant(id).response();
    }

    @PostMapping("/tenants")
    ResponseEntity<CatalogItem> createTenant(@Valid @RequestBody CatalogWrite input) {
        return directory.createTenant(input).created();
    }

    @PutMapping("/tenants/{id}")
    ResponseEntity<CatalogItem> updateTenant(@PathVariable @Positive long id,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody CatalogWrite input) {
        return directory.updateTenant(id, ifMatch, input).response();
    }

    @DeleteMapping("/tenants/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteTenant(@PathVariable @Positive long id) {
        directory.deleteTenant(id);
    }

    @GetMapping("/tenants/{tenantId}/companies")
    CatalogPage listCompanies(@PathVariable @Positive long tenantId, @Valid @ModelAttribute CatalogPagination pagination) {
        return directory.listCompanies(tenantId, pagination);
    }

    @GetMapping("/tenants/{tenantId}/companies/{id}")
    ResponseEntity<CatalogItem> getCompany(@PathVariable @Positive long tenantId, @PathVariable @Positive long id) {
        return directory.getCompany(tenantId, id).response();
    }

    @PostMapping("/tenants/{tenantId}/companies")
    ResponseEntity<CatalogItem> createCompany(@PathVariable @Positive long tenantId, @Valid @RequestBody CatalogWrite input) {
        return directory.createCompany(tenantId, input).created();
    }

    @PutMapping("/tenants/{tenantId}/companies/{id}")
    ResponseEntity<CatalogItem> updateCompany(@PathVariable @Positive long tenantId, @PathVariable @Positive long id,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody CatalogWrite input) {
        return directory.updateCompany(tenantId, id, ifMatch, input).response();
    }

    @DeleteMapping("/tenants/{tenantId}/companies/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteCompany(@PathVariable @Positive long tenantId, @PathVariable @Positive long id) {
        directory.deleteCompany(tenantId, id);
    }
}
