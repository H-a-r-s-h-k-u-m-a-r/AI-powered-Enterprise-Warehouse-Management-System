package com.warehouseos.administration;

import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.administration.EnterpriseSettings.Change;
import com.warehouseos.administration.EnterpriseSettings.Context;
import com.warehouseos.administration.EnterpriseSettings.Inspection;
import com.warehouseos.administration.EnterpriseSettings.Revision;
import com.warehouseos.administration.EnterpriseSettings.Setting;

@RestController
@Profile("local")
@RequestMapping("/api/v1/administration")
class EnterpriseSettingsController {
    private final EnterpriseSettings settings;

    EnterpriseSettingsController(EnterpriseSettings settings) { this.settings = settings; }

    @GetMapping("/settings/{code}")
    ResponseEntity<Inspection> inspect(@PathVariable Setting code, @Valid @ModelAttribute Context context) {
        return response(settings.inspect(code, context));
    }

    @GetMapping("/settings/{code}/history")
    List<Revision> history(@PathVariable Setting code, @Valid @ModelAttribute Context context,
                           @Valid @ModelAttribute CatalogPagination pagination) {
        return settings.history(code, context, pagination);
    }

    @PutMapping("/settings/{code}")
    ResponseEntity<Inspection> publish(@PathVariable Setting code, @Valid @ModelAttribute Context context,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String expected, @RequestBody Change change) {
        return response(settings.publish(code, context, expected, change));
    }

    @GetMapping("/tenants/{tenant}/warehouses/{warehouse}/summaries/settings")
    Map<String, List<EnterpriseSettings.Summary>> summaries(@PathVariable @Positive long tenant,
                                                           @PathVariable @Positive long warehouse) {
        return Map.of("items", settings.summaries(tenant, warehouse));
    }

    private static ResponseEntity<Inspection> response(Inspection result) {
        return ResponseEntity.ok().eTag(Long.toString(result.localVersion())).body(result);
    }
}
