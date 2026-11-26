package com.warehouseos.inbound;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("local")
@RequestMapping(InboundController.ROOT)
class OrdersController {
    private final InboundOrders orders;

    OrdersController(InboundOrders orders) {
        this.orders = orders;
    }

    @PostMapping("/purchase-orders")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> order(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody InboundOrders.Order input) {
        return orders.order(tenant, warehouse, input);
    }

    @PostMapping("/purchase-orders/import")
    JsonNode importOrder(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody InboundOrders.Order input) {
        return orders.importOrder(tenant, warehouse, key, input);
    }

    @PutMapping("/purchase-orders/{id}")
    ResponseEntity<Map<String, Object>> modify(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value = "If-Match", required = false) String expected,
            @Valid @RequestBody InboundOrders.OrderChange input) {
        return InboundController.revision(orders.modifyOrder(tenant, warehouse, id, expected, input), "version");
    }

    @PostMapping("/asns")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> asn(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody InboundOrders.Asn input) {
        return orders.asn(tenant, warehouse, input);
    }

    @PostMapping("/asns/import")
    JsonNode importAsn(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody InboundOrders.Asn input) {
        return orders.importAsn(tenant, warehouse, key, input);
    }

    @PostMapping("/{resource:purchase-orders|asns}/{id}/cancel")
    ResponseEntity<Map<String, Object>> cancel(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable String resource, @PathVariable @Positive long id,
            @RequestHeader(value = "If-Match", required = false) String expected) {
        return InboundController.revision(orders.cancel(tenant, warehouse, id, resource.equals("purchase-orders"), expected), "version");
    }
}
