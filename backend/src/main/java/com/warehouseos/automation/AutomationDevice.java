package com.warehouseos.automation;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;

import static com.warehouseos.automation.AutomationCommands.*;
import static com.warehouseos.automation.AutomationRegistry.*;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class AutomationDevice {
    enum EventKind { HEARTBEAT, ACK, PICK, SHORT_PICK, CARTON_SCAN, SORTED, PRINT_FAILED, MALFORMED }

    record Message(UUID messageId, UUID session, EventKind type, Long commandId, Long addressId,
                   UUID correlationId, BigDecimal quantity, String barcode) {}
    record Connection(Scope scope, Map<String,Object> controller) {
        long id() { return number(controller, "id"); }
    }
    record Decision(String code, Map<String,Object> command, Map<String,Object> route, Map<String,Object> carton) {
        boolean accepted() { return "ACCEPTED".equals(code); }
    }

    private final OpsDatabase db;
    private final AutomationRegistry registry;
    private final AutomationCommands commands;

    AutomationDevice(OpsDatabase db, AutomationRegistry registry, AutomationCommands commands) {
        this.db = db;
        this.registry = registry;
        this.commands = commands;
    }

    private Connection authorize(long tenant, long warehouse, long controller, boolean simulator) {
        var scope = registry.lock(tenant, warehouse, simulator ? "automation.simulate" : "automation.device");
        var registered = db.find("automation.controller_status", scope, controller);
        if (simulator) {
            if (db.count("SELECT count(*) FROM iam.user_profile WHERE id=:actor AND kind='PERSON'", scope, v("actor", db.actor())) != 1) {
                throw new AccessDeniedException("Use a signed operator session for simulator controls.");
            }
        } else if (db.count("""
                SELECT count(*) FROM iam.service_account a JOIN iam.user_warehouse w ON w.user_id=a.user_id
                WHERE a.id=:account AND a.user_id=:actor AND a.enabled AND w.tenant_id=:tenant_id AND w.warehouse_id=:warehouse_id
                """, scope, v("account", registered.get("service_account_id"), "actor", db.actor())) != 1) {
            throw new AccessDeniedException("The signed device identity does not match the registered controller.");
        }
        if (!"ENABLED".equals(registered.get("status"))) throw conflict("The controller is unavailable.");
        return new Connection(scope, registered);
    }

    @Transactional
    public Map<String,Object> connect(long tenant, long warehouse, long controller, boolean simulator, UUID sessionKey) {
        var connection = authorize(tenant, warehouse, controller, simulator);
        var scope = connection.scope();
        commands.sweep(scope, controller);
        var current = current(scope, controller);
        if (current != null && sessionKey.equals(current.get("session_key"))) {
            requireSessionActor(current);
            return present(withoutSessionKey(current));
        }
        var previous = db.optional("SELECT id FROM " + SESSION + FILTER + " AND controller_id=:controller AND session_key=:key",
                scope, v("controller", controller, "key", sessionKey));
        if (previous != null) throw conflict("Start with a fresh session identifier.");
        if (current != null) {
            if (!"STALE".equals(connection.controller().get("connection_status"))) {
                throw conflict("A current session is already connected.");
            }
            close(scope, current);
        }
        var started = db.insert(SESSION, scope, registry.stamp(v("controller_id", controller, "session_key", sessionKey)));
        var visible = withoutSessionKey(started);
        db.audit(current == null ? "CONNECT" : "RECONNECT", "automation_session", scope, null, visible);
        return present(visible);
    }

    @Transactional
    public Map<String,Object> disconnect(long tenant, long warehouse, long controller, boolean simulator, UUID sessionKey) {
        var connection = authorize(tenant, warehouse, controller, simulator);
        var active = requireSession(connection, sessionKey);
        close(connection.scope(), active);
        return v("closed", true);
    }

    private void close(Scope scope, Map<String,Object> session) {
        db.execute("UPDATE " + SESSION + " SET ended_at=clock_timestamp()" + FILTER + " AND id=:id",
                scope, v("id", session.get("id")));
        db.audit("DISCONNECT", "automation_session", scope, withoutSessionKey(session),
                withoutSessionKey(db.find(SESSION, scope, number(session, "id"))));
    }

    @Transactional
    public Map<String,Object> poll(long tenant, long warehouse, long controller, boolean simulator, UUID sessionKey) {
        var connection = authorize(tenant, warehouse, controller, simulator);
        var session = requireSession(connection, sessionKey);
        var scope = connection.scope();
        commands.sweep(scope, controller);
        if ("STALE".equals(connection.controller().get("connection_status"))) {
            return v("command", null, "status", "HEARTBEAT_REQUIRED");
        }
        var queued = db.optional("""
                SELECT c.*,a.address,cfg.acknowledgement_seconds, label.barcode AS label_barcode, lpn.code AS carton_barcode
                FROM automation.command c JOIN automation.station s ON s.id=c.station_id
                JOIN automation.device_address a ON a.id=c.address_id
                JOIN automation.adapter_configuration cfg ON cfg.controller_id=c.controller_id AND cfg.revision=c.config_revision
                LEFT JOIN packing.label_request label ON label.id=c.label_id
                LEFT JOIN packing.carton carton ON carton.id=c.carton_id
                LEFT JOIN inventory.inventory_lpn lpn ON lpn.id=carton.lpn_id
                WHERE c.tenant_id=:tenant_id AND c.warehouse_id=:warehouse_id AND c.controller_id=:controller
                    AND c.status='QUEUED' AND s.status='ENABLED' AND c.queue_until>clock_timestamp()
                ORDER BY c.id LIMIT 1
                """, scope, v("controller", controller));
        if (queued == null) return v("command", null, "status", "IDLE");
        var lease = db.one("SELECT clock_timestamp()+:seconds*interval '1 second' AS deadline",
                scope, v("seconds", queued.get("acknowledgement_seconds")), "Acknowledgement deadline").get("deadline");
        var dispatched = commands.transition(scope, queued, "DISPATCHED", "INITIAL_DISPATCH", v("lease_until", lease));
        db.insert(ATTEMPT, scope, registry.stamp(v("controller_id", controller, "command_id", dispatched.get("id"),
                "session_id", session.get("id"), "lease_until", lease)));
        return v("status", "DISPATCHED", "command", present(v("id", dispatched.get("id"), "kind", dispatched.get("kind"),
                "correlation_id", dispatched.get("correlation_id"), "address_id", queued.get("address_id"), "address", queued.get("address"),
                "quantity", queued.get("quantity"), "label_barcode", queued.get("label_barcode"),
                "carton_barcode", queued.get("carton_barcode"), "destination", queued.get("destination_code"), "lease_until", lease)));
    }

    @Transactional
    public Map<String,Object> receive(long tenant, long warehouse, long controller, boolean simulator, Message input) {
        var connection = authorize(tenant, warehouse, controller, simulator);
        var scope = connection.scope();
        var session = current(scope, controller);
        boolean correctSession = session != null && Objects.equals(session.get("session_key"), input.session());
        if (correctSession) requireSessionActor(session);
        String fingerprint = db.fingerprint(input);
        var previous = db.optional("SELECT * FROM " + EVENT + FILTER + " AND controller_id=:controller AND message_key=:key",
                scope, v("controller", controller, "key", input.messageId()));
        if (previous != null) {
            boolean exact = correctSession && fingerprint.equals(previous.get("fingerprint"));
            if (!exact) {
                commands.finding(scope, controller, null, previous.get("id"), null, "MESSAGE_ID_CONFLICT", "duplicate-" + previous.get("id"));
                return v("status", "REJECTED", "reason_code", "MESSAGE_ID_CONFLICT");
            }
            commands.finding(scope, controller, previous.get("command_id"), previous.get("id"), previous.get("session_id"),
                    "DUPLICATE_EVENT", "replay-" + previous.get("id"));
            return receipt(previous, true);
        }
        commands.sweep(scope, controller);
        Decision decision = !correctSession && input.type() != EventKind.MALFORMED ? reject("UNKNOWN_SESSION", null)
                : verify(connection, session, input);
        var command = decision.command();
        var evidence = db.insert(EVENT, scope, registry.stamp(v("controller_id", controller,
                "message_key", input.messageId(), "session_id", correctSession ? session.get("id") : null,
                "command_id", command == null ? null : command.get("id"), "kind", input.type().name(),
                "quantity", decision.accepted() && input.type() == EventKind.PICK ? input.quantity() : null,
                "status", decision.accepted() ? "ACCEPTED" : "REJECTED",
                "reason_code", decision.code(), "fingerprint", fingerprint)));
        if (decision.accepted()) apply(connection, session, evidence, decision, input.type());
        else commands.finding(scope, controller, evidence.get("command_id"), evidence.get("id"), evidence.get("session_id"),
                decision.code(), "event-" + evidence.get("id"));
        if (input.type() != EventKind.HEARTBEAT || !decision.accepted()) {
            db.audit(decision.accepted() ? "ACCEPT" : "REJECT", "automation_device_event", scope, null,
                    v("id", evidence.get("id"), "status", evidence.get("status"), "kind", evidence.get("kind"),
                            "reason_code", evidence.get("reason_code"), "command_id", evidence.get("command_id"),
                            "controller_id", controller));
        }
        return receipt(evidence, false);
    }

    private Decision verify(Connection connection, Map<String,Object> session, Message message) {
        if (message.type() == EventKind.MALFORMED) return reject("MALFORMED_MESSAGE", null);
        if (message.type() == EventKind.HEARTBEAT) return success(null);
        var scope = connection.scope();
        if (message.type() == EventKind.CARTON_SCAN) return carton(connection, message);
        var command = db.optional("SELECT * FROM " + COMMAND + FILTER + " AND id=:id AND controller_id=:controller",
                scope, v("id", message.commandId(), "controller", connection.id()));
        if (command == null) return reject("COMMAND_NOT_ASSIGNED", null);
        var delivery = db.optional("SELECT * FROM " + ATTEMPT + FILTER + " AND command_id=:id",
                scope, v("id", command.get("id")));
        if (delivery == null || !Objects.equals(session.get("id"), delivery.get("session_id"))) {
            return reject("WRONG_DELIVERY_SESSION", command);
        }
        if (!Objects.equals(message.addressId(), command.get("address_id"))
                || !Objects.equals(message.correlationId(), command.get("correlation_id"))) {
            return reject("COMMAND_REFERENCE_MISMATCH", command);
        }
        if (db.count("SELECT count(*) FROM " + STATION + FILTER + " AND id=:id AND status='ENABLED'",
                scope, v("id", command.get("station_id"))) != 1) return reject("STATION_UNAVAILABLE", command);
        var state = command.get("status");
        var kind = command.get("kind");
        return switch (message.type()) {
            case ACK -> "DISPATCHED".equals(state) ? success(command) : reject("UNEXPECTED_COMMAND_STATE", command);
            case PICK, SHORT_PICK -> pickDecision(scope, command, message);
            case SORTED -> "SORT".equals(kind) && "ACKNOWLEDGED".equals(state) ? success(command) : reject("UNEXPECTED_COMMAND_STATE", command);
            case PRINT_FAILED -> "PRINT".equals(kind) && List.of("DISPATCHED","ACKNOWLEDGED").contains(state)
                    ? success(command) : reject("UNEXPECTED_COMMAND_STATE", command);
            default -> reject("MALFORMED_MESSAGE", command);
        };
    }

    private Decision pickDecision(Scope scope, Map<String,Object> command, Message message) {
        if (!"PTL".equals(command.get("kind")) || !"ACKNOWLEDGED".equals(command.get("status"))) {
            return reject("UNEXPECTED_COMMAND_STATE", command);
        }
        if (message.type() == EventKind.PICK && message.quantity().compareTo(decimal(command, "quantity")) > 0) {
            return reject("PICK_QUANTITY_EXCEEDS_ASSIGNMENT", command);
        }
        if (db.count("""
                SELECT count(*) FROM task.work_task t JOIN wave.pick_detail p ON p.task_id=t.id
                JOIN wave.allocation_result a ON a.id=p.allocation_id AND a.active
                JOIN inventory.reservation r ON r.id=a.reservation_id
                WHERE t.tenant_id=:tenant_id AND t.warehouse_id=:warehouse_id AND t.id=:task AND t.version=:version
                  AND t.status='IN_PROGRESS' AND r.status='ACTIVE' AND r.expires_at>statement_timestamp()
                  AND r.remaining_quantity>=:quantity
                """, scope, v("task", command.get("task_id"), "version", command.get("task_version"),
                "quantity", message.quantity() == null ? BigDecimal.ZERO : message.quantity())) != 1) {
            return reject("PICK_ASSIGNMENT_STALE", command);
        }
        if (db.count("SELECT count(*) FROM " + EVENT + FILTER
                + " AND command_id=:id AND kind IN ('PICK','SHORT_PICK') AND status='ACCEPTED'",
                scope, v("id", command.get("id"))) != 0) return reject("PICK_EVIDENCE_ALREADY_RECORDED", command);
        return success(command);
    }

    private Decision carton(Connection connection, Message message) {
        var kind = connection.controller().get("kind");
        var scope = connection.scope();
        if (!List.of("CONVEYOR", "SCANNER").contains(kind) || db.count("""
                SELECT count(*) FROM automation.device_address a JOIN automation.station s ON s.id=a.station_id
                WHERE a.tenant_id=:tenant_id AND a.warehouse_id=:warehouse_id AND a.id=:address
                    AND a.controller_id=:controller AND s.status='ENABLED'
                """, scope, v("address", message.addressId(), "controller", connection.id())) != 1) {
            return reject("INVALID_SCAN_STATION", null);
        }
        var carton = db.optional("""
                SELECT c.id,c.status,coalesce(sh.destination_code,l.code) AS destination
                FROM packing.carton c JOIN inventory.inventory_lpn i ON i.id=c.lpn_id
                LEFT JOIN shipping.shipment_carton sc ON sc.carton_id=c.id AND sc.active
                LEFT JOIN shipping.shipment sh ON sh.id=sc.shipment_id AND sh.status='PLANNED'
                LEFT JOIN packing.staging_assignment sa ON sa.carton_id=c.id AND sa.status IN ('ASSIGNED','CONFIRMED')
                LEFT JOIN facility.location_master l ON l.id=sa.destination_location_id
                LEFT JOIN packing.label_request label ON label.carton_id=c.id
                WHERE c.tenant_id=:tenant_id AND c.warehouse_id=:warehouse_id AND (i.code=:barcode OR label.barcode=:barcode)
                """, scope, v("barcode", message.barcode()));
        if (carton == null) return reject("UNKNOWN_CARTON", null);
        var route = db.optional("""
                SELECT r.address_id FROM automation.routing_rule r JOIN automation.station s ON s.id=r.station_id
                JOIN automation.controller c ON c.id=r.controller_id
                WHERE r.tenant_id=:tenant_id AND r.warehouse_id=:warehouse_id AND r.destination_code=:destination
                   AND s.status='ENABLED' AND c.status='ENABLED' AND c.kind='SORTER'
                """, scope, v("destination", carton.get("destination")));
        if ("OPEN".equals(carton.get("status")) || route == null) return reject("INVALID_DESTINATION", null);
        if (db.count("SELECT count(*) FROM " + COMMAND + FILTER
                + " AND carton_id=:id AND status IN ('QUEUED','DISPATCHED','ACKNOWLEDGED','BUSINESS_CONFIRMED','OUTCOME_UNKNOWN')",
                scope, v("id", carton.get("id"))) > 0) return new Decision("ACCEPTED", null, null, null);
        return new Decision("ACCEPTED", null, route, carton);
    }

    private void apply(Connection connection, Map<String,Object> session, Map<String,Object> evidence,
            Decision decision, EventKind kind) {
        var scope = connection.scope();
        var command = decision.command();
        switch (kind) {
            case HEARTBEAT -> db.execute("UPDATE " + SESSION + " SET last_heartbeat_at=clock_timestamp()" + FILTER + " AND id=:id",
                    scope, v("id", session.get("id")));
            case ACK -> {
                db.insert("automation.acknowledgement", scope, v("command_id", command.get("id"), "device_event_id", evidence.get("id")));
                commands.transition(scope, command, "ACKNOWLEDGED", "TRANSPORT_ACKNOWLEDGED", Map.of());
            }
            case CARTON_SCAN -> {
                if (decision.route() != null) {
                    var target = registry.target(scope, number(decision.route(), "address_id"), "SORTER");
                    commands.queue(scope, target, "SORT", v("carton_id", decision.carton().get("id"),
                            "destination_code", decision.carton().get("destination")));
                }
            }
            case SORTED -> commands.transition(scope, command, "BUSINESS_CONFIRMED", "SIMULATOR_SORT_RECORDED", Map.of());
            case PRINT_FAILED -> {
                commands.transition(scope, command, "FAILED", "SIMULATOR_PRINT_REJECTED", Map.of());
                commands.finding(scope, connection.id(), command.get("id"), evidence.get("id"), session.get("id"),
                        "PRINT_FAILED", "event-" + evidence.get("id"));
            }
            case PICK, SHORT_PICK -> { }
            default -> throw new IllegalStateException("Unexpected accepted device event");
        }
    }

    private Map<String,Object> current(Scope scope, long controller) {
        return db.optional("SELECT * FROM " + SESSION + FILTER + " AND controller_id=:controller AND ended_at IS NULL",
                scope, v("controller", controller));
    }

    private Map<String,Object> requireSession(Connection connection, UUID key) {
        var session = current(connection.scope(), connection.id());
        if (session == null || !Objects.equals(session.get("session_key"), key)) throw conflict("Reconnect the simulator session.");
        requireSessionActor(session);
        return session;
    }

    private void requireSessionActor(Map<String,Object> session) {
        if (number(session, "actor_id") != db.actor()) throw new AccessDeniedException("The session belongs to another signed identity.");
    }

    private static Map<String,Object> withoutSessionKey(Map<String,Object> session) {
        var displayed = new java.util.LinkedHashMap<>(session);
        displayed.remove("session_key");
        return displayed;
    }

    private static Map<String,Object> receipt(Map<String,Object> event, boolean duplicate) {
        return present(v("id", event.get("id"), "status", event.get("status"), "kind", event.get("kind"),
                "reason_code", event.get("reason_code"), "command_id", event.get("command_id"),
                "correlation_id", event.get("correlation_id"), "duplicate", duplicate));
    }

    private static Decision reject(String code, Map<String,Object> command) {
        return new Decision(code, command, null, null);
    }

    private static Decision success(Map<String,Object> command) {
        return new Decision("ACCEPTED", command, null, null);
    }
}
