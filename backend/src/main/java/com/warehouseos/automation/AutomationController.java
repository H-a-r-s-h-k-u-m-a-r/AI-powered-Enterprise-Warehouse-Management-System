package com.warehouseos.automation;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;

import com.warehouseos.execution.AutomationPickExecution;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

import static com.warehouseos.automation.AutomationDevice.*;

@RestController
@Profile("local")
@RequestMapping("/api/v1/automation/tenants/{tenant}/warehouses/{warehouse}")
class AutomationController {
    private static final int MAX_MESSAGE = 8192;
    private static final Set<String> BASE = Set.of("messageId", "session", "type");

    record Session(@NotNull UUID session) {}

    private final AutomationRegistry registry;
    private final AutomationCommands commands;
    private final AutomationDevice devices;
    private final ObjectReader envelope;

    AutomationController(AutomationRegistry registry, AutomationCommands commands, AutomationDevice devices, ObjectMapper json) {
        this.registry = registry;
        this.commands = commands;
        this.devices = devices;
        this.envelope = json.reader()
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @GetMapping("/{collection}")
    public Object list(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable String collection, @RequestParam(defaultValue="0") @PositiveOrZero long after) {
        return registry.list(tenant, warehouse, collection, after);
    }

    @PostMapping("/controllers")
    public Object register(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody AutomationRegistry.Controller input) {
        return registry.controller(tenant, warehouse, null, null, input);
    }

    @PutMapping("/controllers/{id}")
    public Object configure(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value="If-Match", required=false) String version,
            @Valid @RequestBody AutomationRegistry.Controller input) {
        return registry.controller(tenant, warehouse, id, version, input);
    }

    @PostMapping("/stations")
    public Object station(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody AutomationRegistry.Station input) {
        return registry.station(tenant, warehouse, input);
    }

    @PutMapping("/stations/{id}/status")
    public Object stationStatus(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value="If-Match", required=false) String version,
            @Valid @RequestBody AutomationRegistry.Status input) {
        return registry.status(tenant, warehouse, id, version, input);
    }

    @PostMapping("/addresses")
    public Object address(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody AutomationRegistry.Address input) {
        return registry.address(tenant, warehouse, input);
    }

    @PostMapping("/routes")
    public Object route(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody AutomationRegistry.Route input) {
        return registry.route(tenant, warehouse, input);
    }

    @PostMapping("/ptl")
    public Object activate(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="If-Match", required=false) String version,
            @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody AutomationCommands.Activate input) {
        return commands.activate(tenant, warehouse, version, key, input);
    }

    @GetMapping("/ptl/{id}")
    public Object assignment(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id) {
        return commands.operatorAssignment(tenant, warehouse, id);
    }

    @PostMapping("/prints")
    public Object print(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody AutomationCommands.Print input) {
        return commands.print(tenant, warehouse, key, input);
    }

    @PostMapping("/commands/{id}/cancel")
    public Object cancel(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value="If-Match", required=false) String version) {
        return commands.cancel(tenant, warehouse, id, version);
    }

    @PostMapping("/events/{id}/apply-pick")
    public Object apply(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @Valid @RequestBody(required=false) AutomationPickExecution.Scans input) {
        return commands.applyPick(tenant, warehouse, id, input);
    }

    @PostMapping("/diagnostics/sweep")
    public Object inspect(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse) {
        return commands.inspect(tenant, warehouse, false);
    }

    @PostMapping("/diagnostics/scheduled-sweep")
    public Object scheduledInspect(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            HttpServletRequest request) {
        requireLoopback(request);
        return commands.inspect(tenant, warehouse, true);
    }

    @GetMapping("/summaries/{kind}")
    public Object summaries(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable String kind) {
        return registry.summary(tenant, warehouse, kind);
    }

    @PostMapping("/{channel:device|simulator}/{controller}/{action:connect|poll|disconnect}")
    public Object connection(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long controller, @PathVariable String channel, @PathVariable String action,
            @Valid @RequestBody Session input, HttpServletRequest request) {
        requireLoopback(request);
        boolean simulated = "simulator".equals(channel);
        return switch (action) {
            case "connect" -> devices.connect(tenant, warehouse, controller, simulated, input.session());
            case "poll" -> devices.poll(tenant, warehouse, controller, simulated, input.session());
            case "disconnect" -> devices.disconnect(tenant, warehouse, controller, simulated, input.session());
            default -> throw new IllegalStateException("Unexpected connection action");
        };
    }

    @PostMapping(path="/{channel:device|simulator}/{controller}/events", consumes=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> receive(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long controller, @PathVariable String channel, HttpServletRequest request) throws IOException {
        requireLoopback(request);
        var receipt = devices.receive(tenant, warehouse, controller, "simulator".equals(channel), message(request));
        return ResponseEntity.status("REJECTED".equals(receipt.get("status")) ? 422 : 200).body(receipt);
    }

    private Message message(HttpServletRequest request) throws IOException {
        byte[] input = request.getInputStream().readNBytes(MAX_MESSAGE + 1);
        if (input.length <= MAX_MESSAGE) {
            try {
                return parse(envelope.readTree(input));
            } catch (IllegalArgumentException | tools.jackson.core.JacksonException exception) {
                // Persist a fixed rejection code. Arbitrary input and parser error messages are discarded.
            }
        }
        return new Message(UUID.randomUUID(), null, EventKind.MALFORMED, null, null, null, null, null);
    }

    private static Message parse(JsonNode node) {
        if (node == null || !node.isObject()) throw new IllegalArgumentException();
        UUID key = uuid(node, "messageId");
        UUID session = uuid(node, "session");
        var kind = EventKind.valueOf(string(node, "type", 24));
        if (kind == EventKind.HEARTBEAT) {
            fields(node, List.of());
            return new Message(key, session, kind, null, null, null, null, null);
        }
        if (kind == EventKind.CARTON_SCAN) {
            fields(node, List.of("addressId", "barcode"));
            String barcode = string(node, "barcode", 80);
            if (!barcode.matches("[A-Z0-9][A-Z0-9._:-]{0,79}")) throw new IllegalArgumentException();
            return new Message(key, session, kind, null, id(node, "addressId"), null, null, barcode);
        }
        if (kind == EventKind.MALFORMED) throw new IllegalArgumentException();
        var names = List.of("commandId", "addressId", "correlationId");
        BigDecimal quantity = null;
        if (kind == EventKind.PICK) {
            fields(node, List.of("commandId", "addressId", "correlationId", "quantity"));
            String raw = string(node, "quantity", 25);
            if (!raw.matches("[0-9]{1,18}(\\.[0-9]{1,6})?")) throw new IllegalArgumentException();
            quantity = new BigDecimal(raw).stripTrailingZeros();
            if (quantity.signum() <= 0) throw new IllegalArgumentException();
        } else {
            fields(node, names);
        }
        return new Message(key, session, kind, id(node, "commandId"), id(node, "addressId"),
                uuid(node, "correlationId"), quantity, null);
    }

    private static void fields(JsonNode node, List<String> extra) {
        if (node.size() != BASE.size() + extra.size() || !extra.stream().allMatch(node::has)) throw new IllegalArgumentException();
    }

    private static UUID uuid(JsonNode node, String field) {
        String value = string(node, field, 36);
        if (value.length() != 36) throw new IllegalArgumentException();
        return UUID.fromString(value);
    }

    private static long id(JsonNode node, String field) {
        String value = string(node, field, 19);
        if (!value.matches("[1-9][0-9]{0,18}")) throw new IllegalArgumentException();
        return Long.parseLong(value);
    }

    private static String string(JsonNode node, String field, int max) {
        var value = node.get(field);
        if (value == null || !value.isString() || value.asString().length() > max) throw new IllegalArgumentException();
        return value.asString();
    }

    private static void requireLoopback(HttpServletRequest request) {
        if (!Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1").contains(request.getRemoteAddr())) {
            throw new AccessDeniedException("WarehouseOS simulator transport is loopback only.");
        }
    }
}
