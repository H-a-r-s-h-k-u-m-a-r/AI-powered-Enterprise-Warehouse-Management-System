package com.warehouseos.facility;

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
public class FacilityController {

    private final FacilityDirectory directory;

    FacilityController(FacilityDirectory directory) {
        this.directory = directory;
    }

    @GetMapping("/companies/{companyId}/warehouses")
    CatalogPage listWarehouses(@PathVariable @Positive long companyId, @Valid @ModelAttribute CatalogPagination pagination) {
        return directory.listWarehouses(companyId, pagination);
    }

    @GetMapping("/companies/{companyId}/warehouses/{id}")
    ResponseEntity<CatalogItem> getWarehouse(@PathVariable @Positive long companyId, @PathVariable @Positive long id) {
        return directory.getWarehouse(companyId, id).response();
    }

    @PostMapping("/companies/{companyId}/warehouses")
    ResponseEntity<CatalogItem> createWarehouse(@PathVariable @Positive long companyId, @Valid @RequestBody CatalogWrite input) {
        return directory.createWarehouse(companyId, input).created();
    }

    @PutMapping("/companies/{companyId}/warehouses/{id}")
    ResponseEntity<CatalogItem> updateWarehouse(@PathVariable @Positive long companyId, @PathVariable @Positive long id,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody CatalogWrite input) {
        return directory.updateWarehouse(companyId, id, ifMatch, input).response();
    }

    @DeleteMapping("/companies/{companyId}/warehouses/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteWarehouse(@PathVariable @Positive long companyId, @PathVariable @Positive long id) {
        directory.deleteWarehouse(companyId, id);
    }

    @GetMapping("/warehouses/{warehouseId}/zones")
    CatalogPage listZones(@PathVariable @Positive long warehouseId, @Valid @ModelAttribute CatalogPagination pagination) {
        return directory.listZones(warehouseId, pagination);
    }

    @GetMapping("/warehouses/{warehouseId}/zones/{id}")
    ResponseEntity<CatalogItem> getZone(@PathVariable @Positive long warehouseId, @PathVariable @Positive long id) {
        return directory.getZone(warehouseId, id).response();
    }

    @PostMapping("/warehouses/{warehouseId}/zones")
    ResponseEntity<CatalogItem> createZone(@PathVariable @Positive long warehouseId, @Valid @RequestBody CatalogWrite input) {
        return directory.createZone(warehouseId, input).created();
    }

    @PutMapping("/warehouses/{warehouseId}/zones/{id}")
    ResponseEntity<CatalogItem> updateZone(@PathVariable @Positive long warehouseId, @PathVariable @Positive long id,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody CatalogWrite input) {
        return directory.updateZone(warehouseId, id, ifMatch, input).response();
    }

    @DeleteMapping("/warehouses/{warehouseId}/zones/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteZone(@PathVariable @Positive long warehouseId, @PathVariable @Positive long id) {
        directory.deleteZone(warehouseId, id);
    }

    @GetMapping("/warehouses/{warehouseId}/zones/{zoneId}/locations")
    CatalogPage listLocations(@PathVariable @Positive long warehouseId, @PathVariable @Positive long zoneId, @Valid @ModelAttribute CatalogPagination pagination) {
        return directory.listLocations(warehouseId, zoneId, pagination);
    }

    @GetMapping("/warehouses/{warehouseId}/zones/{zoneId}/locations/{id}")
    ResponseEntity<CatalogItem> getLocation(@PathVariable @Positive long warehouseId, @PathVariable @Positive long zoneId, @PathVariable @Positive long id) {
        return directory.getLocation(warehouseId, zoneId, id).response();
    }

    @PostMapping("/warehouses/{warehouseId}/zones/{zoneId}/locations")
    ResponseEntity<CatalogItem> createLocation(@PathVariable @Positive long warehouseId, @PathVariable @Positive long zoneId, @Valid @RequestBody CatalogWrite input) {
        return directory.createLocation(warehouseId, zoneId, input).created();
    }

    @PutMapping("/warehouses/{warehouseId}/zones/{zoneId}/locations/{id}")
    ResponseEntity<CatalogItem> updateLocation(@PathVariable @Positive long warehouseId, @PathVariable @Positive long zoneId, @PathVariable @Positive long id,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody CatalogWrite input) {
        return directory.updateLocation(warehouseId, zoneId, id, ifMatch, input).response();
    }

    @DeleteMapping("/warehouses/{warehouseId}/zones/{zoneId}/locations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteLocation(@PathVariable @Positive long warehouseId, @PathVariable @Positive long zoneId, @PathVariable @Positive long id) {
        directory.deleteLocation(warehouseId, zoneId, id);
    }
}
