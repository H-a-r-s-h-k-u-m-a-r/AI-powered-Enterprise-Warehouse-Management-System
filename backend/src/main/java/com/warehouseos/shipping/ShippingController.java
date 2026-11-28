package com.warehouseos.shipping;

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
@RequestMapping(ShippingData.ROOT)
class ShippingController {
    private final ShippingPlanning planning;
    private final ShippingYard yard;
    private final ShippingLoading loading;
    private final ShippingVerification verification;
    private final ShipmentConfirmation confirmation;
    private final ShippingTransport transport;

    ShippingController(ShippingPlanning planning,ShippingYard yard,ShippingLoading loading,ShippingVerification verification,
            ShipmentConfirmation confirmation,ShippingTransport transport) {
        this.planning=planning;this.yard=yard;this.loading=loading;this.verification=verification;
        this.confirmation=confirmation;this.transport=transport;
    }

    @PutMapping("/policies")
    ResponseEntity<Map<String,Object>> policy(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(value="If-Match",required=false) String version,@Valid @RequestBody ShippingPlanning.PolicyWrite input) {
        return response(planning.policy(tenant,warehouse,version,input));
    }

    @PostMapping("/shipments")
    JsonNode shipment(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody ShippingPlanning.Shipment input) {
        return planning.shipment(tenant,warehouse,key,input);
    }

    @PostMapping("/shipments/{id}/cancel")
    ResponseEntity<Map<String,Object>> cancelShipment(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody ShippingPlanning.Reason input) {
        return response(planning.cancelShipment(tenant,warehouse,id,version,input));
    }

    @PostMapping("/trailers")
    ResponseEntity<Map<String,Object>> trailer(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @Valid @RequestBody ShippingYard.Trailer input) {
        return response(yard.trailer(tenant,warehouse,input));
    }

    @PutMapping("/gates/{id}")
    ResponseEntity<Map<String,Object>> gate(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody ShippingYard.Gate input) {
        return response(yard.gate(tenant,warehouse,id,version,input));
    }

    @PostMapping("/visits")
    JsonNode arrive(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody ShippingYard.Visit input) {
        return yard.arrive(tenant,warehouse,key,input);
    }

    @PostMapping("/appointments")
    ResponseEntity<Map<String,Object>> schedule(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @Valid @RequestBody ShippingYard.Appointment input) {
        return response(yard.schedule(tenant,warehouse,input));
    }

    @PostMapping("/appointments/{id}/{action:activate|release}")
    ResponseEntity<Map<String,Object>> dock(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@PathVariable String action,@RequestHeader(value="If-Match",required=false) String version) {
        return response(yard.appointment(tenant,warehouse,id,version,"activate".equals(action)));
    }

    @PostMapping("/loads")
    JsonNode createLoad(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody ShippingPlanning.Load input) {
        return planning.createLoad(tenant,warehouse,key,input);
    }

    @PostMapping("/loads/{id}/assign")
    JsonNode assign(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestHeader(value="If-Match",required=false) String version,@RequestHeader(value="Idempotency-Key",required=false) String key,
            @Valid @RequestBody ShippingPlanning.Assign input) {
        return planning.assign(tenant,warehouse,id,version,key,input);
    }

    @PostMapping("/loads/{id}/cancel")
    ResponseEntity<Map<String,Object>> cancelLoad(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody ShippingPlanning.Reason input) {
        return response(loading.cancel(tenant,warehouse,id,version,input));
    }

    @PostMapping("/loads/{id}/rf/{action:load|unload}")
    JsonNode scan(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @PathVariable String action,@RequestHeader(value="If-Match",required=false) String version,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody ShippingLoading.Scan input) {
        boolean unload="unload".equals(action);
        try {
            return loading.scan(tenant,warehouse,id,version,key,input,unload);
        } catch (ShippingLoading.ScanConflict rejected) {
            verification.rejectedScan(tenant,warehouse,id,key,input,unload,rejected.code);
            throw rejected;
        }
    }

    @PostMapping("/loads/{id}/short")
    JsonNode shortShip(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestHeader(value="If-Match",required=false) String version,@RequestHeader(value="Idempotency-Key",required=false) String key,
            @Valid @RequestBody ShippingLoading.ShortShipment input) {
        return loading.shortShipment(tenant,warehouse,id,version,key,input);
    }

    @PostMapping("/loads/{id}/verify")
    Map<String,Object> verify(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version) {
        return verification.verify(tenant,warehouse,id,version);
    }

    @PostMapping("/loads/{id}/close")
    JsonNode close(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestHeader(value="If-Match",required=false) String version,@RequestHeader(value="Idempotency-Key",required=false) String key,
            @Valid @RequestBody ShippingVerification.Close input) {
        return verification.close(tenant,warehouse,id,version,key,input);
    }

    @PostMapping("/loads/{id}/reopen")
    JsonNode reopen(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestHeader(value="If-Match",required=false) String version,@RequestHeader(value="Idempotency-Key",required=false) String key,
            @Valid @RequestBody ShippingPlanning.Reason input) {
        return verification.reopen(tenant,warehouse,id,version,key,input);
    }

    @PostMapping("/loads/{id}/exceptions")
    Map<String,Object> report(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestHeader(value="If-Match",required=false) String version,@Valid @RequestBody ShippingVerification.Report input) {
        return verification.report(tenant,warehouse,id,version,input);
    }

    @PostMapping("/exceptions/{id}/resolve")
    ResponseEntity<Map<String,Object>> resolve(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody ShippingPlanning.Reason input) {
        return response(verification.resolve(tenant,warehouse,id,version,input));
    }

    @PostMapping("/shipments/{id}/confirm")
    JsonNode confirm(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestHeader(value="If-Match",required=false) String version,@RequestHeader(value="Idempotency-Key",required=false) String key,
            @Valid @RequestBody ShipmentConfirmation.Command input) {
        try {
            return confirmation.confirm(tenant,warehouse,id,version,key,input);
        } catch (DataIntegrityViolationException rejected) {
            String reason="The shipment did not reconcile with its loaded stock and fulfillment evidence.";
            confirmation.failed(tenant,warehouse,id,version,key,reason);
            throw conflict(reason);
        } catch (ResponseStatusException rejected) {
            if (rejected.getStatusCode().value()==409) {
                confirmation.failed(tenant,warehouse,id,version,key,rejected.getReason()==null?"The confirmation was rejected.":rejected.getReason());
            }
            throw rejected;
        }
    }

    @PostMapping("/loads/{id}/dispatch")
    JsonNode dispatch(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestHeader(value="If-Match",required=false) String version,@RequestHeader(value="Idempotency-Key",required=false) String key,
            @Valid @RequestBody ShippingTransport.Departure input) {
        return transport.dispatch(tenant,warehouse,id,version,key,input);
    }

    @PostMapping("/documents")
    JsonNode document(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody ShippingTransport.Document input) {
        return transport.document(tenant,warehouse,key,input);
    }

    private static ResponseEntity<Map<String,Object>> response(Map<String,Object> body) {
        var response=ResponseEntity.ok();
        if (body.get("version")!=null) response.eTag(body.get("version").toString());
        return response.body(body);
    }
}
