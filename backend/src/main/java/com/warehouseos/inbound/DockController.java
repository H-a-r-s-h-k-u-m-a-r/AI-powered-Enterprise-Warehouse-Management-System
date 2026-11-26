package com.warehouseos.inbound;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("local")
@RequestMapping(InboundController.ROOT)
class DockController {
    private final InboundDock dock;

    DockController(InboundDock dock) {
        this.dock = dock;
    }

    @PostMapping("/appointments")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> schedule(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody InboundDock.Appointment input) {
        return dock.schedule(tenant, warehouse, input);
    }

    @PostMapping("/shipments")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> shipment(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody InboundDock.Shipment input) {
        return dock.shipment(tenant, warehouse, input);
    }

    @PostMapping("/shipments/{id}/arrive")
    ResponseEntity<Map<String, Object>> arrive(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value = "If-Match", required = false) String expected,
            @Valid @RequestBody InboundDock.Arrival input) {
        return InboundController.revision(dock.arrive(tenant, warehouse, id, expected, input), "version");
    }

    @PostMapping("/{resource:appointments|shipments}/{id}/cancel")
    ResponseEntity<Map<String, Object>> cancel(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable String resource, @PathVariable @Positive long id,
            @RequestHeader(value = "If-Match", required = false) String expected) {
        return InboundController.revision(dock.close(tenant, warehouse, id, expected, resource.equals("appointments"), true), "version");
    }

    @PostMapping("/shipments/{id}/complete")
    ResponseEntity<Map<String, Object>> complete(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value = "If-Match", required = false) String expected) {
        return InboundController.revision(dock.close(tenant, warehouse, id, expected, false, false), "version");
    }
}
