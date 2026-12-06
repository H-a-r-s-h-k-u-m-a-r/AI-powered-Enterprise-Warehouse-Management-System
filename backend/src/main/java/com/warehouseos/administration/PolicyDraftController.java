package com.warehouseos.administration;

import java.util.Locale;
import java.util.Map;

import com.warehouseos.automation.AutomationRegistry;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.inbound.DirectedPutaway;
import com.warehouseos.inbound.InboundPolicy;
import com.warehouseos.inventory.InventoryPolicy;
import com.warehouseos.outbound.OutboundPolicy;
import com.warehouseos.shipping.ShippingPlanning;
import com.warehouseos.wave.WaveSettings;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("local")
@RequestMapping("/api/v1/administration/tenants/{tenant}/warehouses/{warehouse}/policies")
class PolicyDraftController {
    private final PolicyDrafts drafts;

    PolicyDraftController(PolicyDrafts drafts) {
        this.drafts = drafts;
    }

    @GetMapping("/{family}/drafts")
    ResultPage<Map<String,Object>> list(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
                                       @PathVariable PolicyDrafts.Family family, @RequestParam(required = false) @Size(max = 60) String code,
                                       @Valid @ModelAttribute CatalogPagination pagination) {
        return drafts.list(tenant, warehouse, family, code, pagination);
    }

    @GetMapping("/{family}/drafts/{id}")
    ResponseEntity<Map<String,Object>> read(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
                                          @PathVariable PolicyDrafts.Family family, @PathVariable @Positive long id) {
        return response(HttpStatus.OK, drafts.read(tenant, warehouse, family, id));
    }

    @PostMapping("/SHIPPING/drafts")
    ResponseEntity<Map<String,Object>> createShipping(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String expected,
            @RequestBody @Valid ShippingPlanning.PolicyWrite input) {
        return response(HttpStatus.CREATED, drafts.createShipping(tenant, warehouse, expected, input));
    }

    @PostMapping("/OUTBOUND/drafts")
    ResponseEntity<Map<String,Object>> createOutbound(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String expected,
            @RequestBody @Valid OutboundPolicy.Settings input) {
        return response(HttpStatus.CREATED, drafts.createOutbound(tenant, warehouse, expected, input));
    }

    @PostMapping("/RECEIVING/drafts")
    ResponseEntity<Map<String,Object>> createReceiving(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String expected,
            @RequestBody @Valid InboundPolicy.Write input) {
        return response(HttpStatus.CREATED, drafts.createReceiving(tenant, warehouse, expected, input));
    }

    @PostMapping("/INVENTORY/drafts")
    ResponseEntity<Map<String,Object>> createInventory(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String expected,
            @RequestBody @Valid InventoryPolicy.Settings input) {
        return response(HttpStatus.CREATED, drafts.createInventory(tenant, warehouse, expected, input));
    }

    @PostMapping("/ALLOCATION/drafts")
    ResponseEntity<Map<String,Object>> createAllocation(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String expected,
            @RequestBody @Valid WaveSettings.Strategy input) {
        return response(HttpStatus.CREATED, drafts.createAllocation(tenant, warehouse, expected, input));
    }

    @PostMapping("/WAVE_RELEASE/drafts")
    ResponseEntity<Map<String,Object>> createRelease(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String expected,
            @RequestBody @Valid WaveSettings.ReleasePolicy input) {
        return response(HttpStatus.CREATED, drafts.createRelease(tenant, warehouse, expected, input));
    }

    @PostMapping("/PUTAWAY/drafts")
    ResponseEntity<Map<String,Object>> createPutaway(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String expected,
            @RequestBody @Valid DirectedPutaway.Strategy input) {
        return response(HttpStatus.CREATED, drafts.createPutaway(tenant, warehouse, expected, input));
    }

    @PostMapping("/PICKING/drafts")
    ResponseEntity<Map<String,Object>> createPicking(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestParam @Size(max = 19) String code, @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String expected,
            @RequestBody @Valid WaveSettings.Location input) {
        return response(HttpStatus.CREATED, drafts.createPicking(tenant, warehouse, PolicyDrafts.resourceId(code), expected, input));
    }

    @PostMapping("/AUTOMATION/drafts")
    ResponseEntity<Map<String,Object>> createAutomation(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestParam @Size(max = 19) String code, @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String expected,
            @RequestBody @Valid AutomationRegistry.Timing input) {
        return response(HttpStatus.CREATED, drafts.createAutomation(tenant, warehouse, PolicyDrafts.resourceId(code), expected, input));
    }

    @PostMapping("/{family}/drafts/{id}/{action:validate|activate|retire}")
    ResponseEntity<Map<String,Object>> transition(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable PolicyDrafts.Family family, @PathVariable @Positive long id, @PathVariable String action,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String expected) {
        return response(HttpStatus.OK, drafts.transition(tenant, warehouse, family, id,
                PolicyDrafts.Action.valueOf(action.toUpperCase(Locale.ROOT)), expected));
    }

    private static ResponseEntity<Map<String,Object>> response(HttpStatus status, Map<String,Object> draft) {
        return ResponseEntity.status(status).eTag(draft.get("version").toString()).body(draft);
    }
}
