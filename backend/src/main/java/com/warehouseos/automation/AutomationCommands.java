package com.warehouseos.automation;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.warehouseos.execution.AutomationPickExecution;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import tools.jackson.databind.JsonNode;

import static com.warehouseos.automation.AutomationRegistry.*;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class AutomationCommands {
    static final String COMMAND = "automation.command";
    static final String SESSION = "automation.connection_session";
    static final String EVENT = "automation.device_event";
    static final String ATTEMPT = "automation.command_attempt";

    record Activate(@Positive long taskId, @Positive long addressId) {}
    record Print(@Positive long labelId, @Positive long addressId, @Positive Long reprintOf) {}

    private final OpsDatabase db;
    private final AutomationRegistry registry;
    private final AutomationPickExecution picks;

    AutomationCommands(OpsDatabase db, AutomationRegistry registry, AutomationPickExecution picks) {
        this.db = db;
        this.registry = registry;
        this.picks = picks;
    }

    @Transactional
    public JsonNode activate(long tenant, long warehouse, String version, String key, Activate input) {
        var scope = registry.lock(tenant, warehouse, "automation.dispatch");
        db.scope(tenant, warehouse, "execution.pick");
        return db.replay(scope, "AUTOMATION_PTL", key, v("input", input, "version", version), () -> {
            var target = registry.target(scope, input.addressId(), "PTL");
            var assignment = picks.assignment(scope, input.taskId(), version, number(target, "location_id"));
            if (db.count("SELECT count(*) FROM " + COMMAND + FILTER + "\n" + """
                     AND task_id=:task AND status IN ('QUEUED','DISPATCHED','ACKNOWLEDGED','OUTCOME_UNKNOWN')
                    """, scope, v("task", input.taskId())) > 0) throw conflict("This task already has an outstanding station command.");
            return queue(scope, target, "PTL", v("task_id", input.taskId(),
                    "task_version", assignment.get("version"), "quantity", assignment.get("quantity")));
        });
    }

    @Transactional
    public JsonNode print(long tenant, long warehouse, String key, Print input) {
        var scope = registry.lock(tenant, warehouse, "automation.dispatch");
        return db.replay(scope, "AUTOMATION_PRINT", key, input, () -> {
            var target = registry.target(scope, input.addressId(), "PRINTER");
            db.find("packing.label_request", scope, input.labelId());
            if (db.count("""
                    SELECT count(*) FROM packing.label_generation WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                        AND request_id=:label AND action='GENERATE'
                    """, scope, v("label", input.labelId())) != 1) throw conflict("Generate the internal label before queuing a print.");
            String parentFilter = " AND reprint_of IS NULL";
            if (input.reprintOf() != null) {
                var prior = db.find(COMMAND, scope, input.reprintOf());
                if (!"PRINT".equals(prior.get("kind")) || !List.of("FAILED","TIMED_OUT").contains(prior.get("status"))
                        || number(prior, "label_id") != input.labelId()) {
                    throw conflict("Reprint requires a reported failure or a queue timeout before delivery.");
                }
                if (db.count("""
                        SELECT count(*) FROM automation.command WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                        AND label_id=:label AND reprint_of IS NOT NULL
                        """, scope, v("label", input.labelId())) >= 2) throw conflict("This label has exhausted its two reviewed reprints.");
                parentFilter = " AND reprint_of=:parent";
            }
            if (db.count("SELECT count(*) FROM " + COMMAND + FILTER + " AND label_id=:label" + parentFilter,
                    scope, v("label", input.labelId(), "parent", input.reprintOf())) > 0) {
                throw conflict("This print or reprint has already been queued.");
            }
            return queue(scope, target, "PRINT", v("label_id", input.labelId(), "reprint_of", input.reprintOf()));
        });
    }

    Map<String,Object> queue(Scope scope, Map<String,Object> target, String kind, Map<String,Object> fields) {
        var deadline = db.one("SELECT clock_timestamp()+:seconds*interval '1 second' AS deadline",
                scope, v("seconds", target.get("queue_seconds")), "Queue deadline");
        fields.putAll(v("controller_id", target.get("controller_id"), "station_id", target.get("station_id"),
                "address_id", target.get("id"), "config_revision", target.get("version"), "kind", kind,
                "queue_until", deadline.get("deadline"), "status", "QUEUED"));
        var command = db.insert(COMMAND, scope, registry.stamp(fields));
        history(scope, command, "QUEUED");
        db.audit("QUEUE", "automation_command", scope, null, command);
        publish(scope, command);
        return command;
    }

    @Transactional
    public Map<String,Object> cancel(long tenant, long warehouse, long id, String version) {
        var scope = registry.lock(tenant, warehouse, "automation.dispatch");
        var command = db.find(COMMAND, scope, id);
        match(version, number(command, "version"));
        if (!List.of("QUEUED", "ACKNOWLEDGED").contains(command.get("status"))
                || "ACKNOWLEDGED".equals(command.get("status")) && !"PTL".equals(command.get("kind"))
                || db.count("SELECT count(*) FROM " + EVENT + FILTER
                        + " AND command_id=:id AND kind IN ('PICK','SHORT_PICK') AND status='ACCEPTED'", scope, v("id", id)) != 0) {
            throw conflict("Only an undelivered command or an acknowledged PTL assignment without pick evidence can be cancelled.");
        }
        return present(transition(scope, command, "CANCELLED", "OPERATOR_CANCELLED", Map.of()));
    }

    @Transactional
    public Map<String,Object> applyPick(long tenant, long warehouse, long id, AutomationPickExecution.Scans input) {
        var scope = registry.lock(tenant, warehouse, "automation.review");
        db.scope(tenant, warehouse, "execution.pick");
        var event = db.find(EVENT, scope, id);
        if (!"ACCEPTED".equals(event.get("status")) || !List.of("PICK", "SHORT_PICK").contains(event.get("kind"))) {
            throw conflict("This event is not accepted PTL business evidence.");
        }
        var found = db.optional("SELECT * FROM automation.pick_application" + FILTER + " AND device_event_id=:id", scope, v("id", id));
        if (found != null) return present(found);
        var command = db.find(COMMAND, scope, number(event, "command_id"));
        if (!"PTL".equals(command.get("kind")) || !"ACKNOWLEDGED".equals(command.get("status"))) {
            throw conflict("The command no longer accepts business confirmation.");
        }
        String version = "\"" + number(command, "task_version") + "\"";
        var station = registry.target(scope, number(command, "address_id"), "PTL");
        var assignment = picks.assignment(scope, number(command, "task_id"), version, number(station, "location_id"));
        long task = number(command, "task_id");
        long taskVersion = number(command, "task_version");
        JsonNode business;
        if ("PICK".equals(event.get("kind"))) {
            if (input == null) throw invalid("Provide the actual item, location, LPN and tote scans.");
            BigDecimal quantity = decimal(event, "quantity");
            if (quantity.compareTo(decimal(assignment, "quantity")) > 0) throw conflict("The pick remainder changed.");
            business = picks.confirm(scope, task, taskVersion, id, quantity, input);
        } else {
            business = picks.shortPick(scope, task, taskVersion, id);
        }
        var applied = db.insert("automation.pick_application", scope, registry.stamp(v("command_id", command.get("id"),
                "device_event_id", id, "business_record_id", business.get("id").asLong())));
        transition(scope, command, "BUSINESS_CONFIRMED", "BUSINESS_EVIDENCE_APPLIED", Map.of());
        db.audit("APPLY", "automation_pick_application", scope, null, applied);
        return present(applied);
    }

    Map<String,Object> transition(Scope scope, Map<String,Object> command, String state, String reason, Map<String,Object> additional) {
        var fields = v("status", state);
        fields.putAll(additional);
        var next = db.revise(COMMAND, scope, command, fields);
        history(scope, next, reason);
        db.audit(state, "automation_command", scope, command, next);
        publish(scope, next);
        return next;
    }

    private void history(Scope scope, Map<String,Object> command, String reason) {
        db.insert("automation.command_history", scope, registry.stamp(v("command_id", command.get("id"),
                "status", command.get("status"), "reason_code", reason)));
    }

    private void publish(Scope scope, Map<String,Object> command) {
        db.event("automation.command." + command.get("status").toString().toLowerCase(java.util.Locale.ROOT),
                "automation_command", scope, number(command, "id"),
                v("schema_version", 1, "kind", command.get("kind"), "status", command.get("status"),
                        "controller_id", command.get("controller_id"), "version", command.get("version")));
    }

    void finding(Scope scope, Object controller, Object command, Object deviceEvent, Object session, String code, String key) {
        db.execute("""
                INSERT INTO automation.exception(tenant_id,warehouse_id,controller_id,command_id,device_event_id,session_id,
                    code,evidence_key,actor_id,correlation_id)
                VALUES (:tenant_id,:warehouse_id,:controller,:command,:event,:session,:code,:key,:actor_id,:correlation_id)
                ON CONFLICT (tenant_id,warehouse_id,controller_id,evidence_key) DO NOTHING
                """, scope, registry.stamp(v("controller", controller, "command", command, "event", deviceEvent,
                        "session", session, "code", code, "key", key)));
    }

    @Transactional
    public Map<String,Object> inspect(long tenant, long warehouse, boolean scheduled) {
        var scope = registry.lock(tenant, warehouse, scheduled ? "automation.monitor" : "automation.diagnose");
        if (scheduled && db.count("""
                SELECT count(*) FROM iam.user_profile WHERE id=:id AND kind='SERVICE'
                """, scope, v("id", db.actor())) != 1) {
            throw new org.springframework.security.access.AccessDeniedException("Use the scheduled service identity.");
        }
        return v("examined", sweep(scope, null));
    }

    @Transactional(readOnly=true)
    public Map<String,Object> operatorAssignment(long tenant, long warehouse, long id) {
        var scope = db.scope(tenant, warehouse, "automation.read");
        db.scope(tenant, warehouse, "execution.read");
        return present(db.one("""
                SELECT c.id,c.status,c.task_id,c.task_version,c.quantity AS display_quantity,c.correlation_id,
                       s.code AS station,a.address,p.item_code,p.base_uom,p.location_code,p.lpn_code,p.lot_code,
                       r.remaining_quantity,t.status AS task_status,t.version AS current_task_version,
                       e.id AS evidence_id,e.kind AS evidence_kind
                FROM automation.command c JOIN automation.station s ON s.id=c.station_id
                JOIN automation.device_address a ON a.id=c.address_id
                JOIN task.work_task t ON t.id=c.task_id JOIN wave.pick_detail d ON d.task_id=t.id
                JOIN wave.allocation_result ar ON ar.id=d.allocation_id
                JOIN inventory.reservation r ON r.id=ar.reservation_id JOIN inventory.position p ON p.id=r.balance_id
                LEFT JOIN automation.device_event e ON e.command_id=c.id AND e.status='ACCEPTED' AND e.kind IN ('PICK','SHORT_PICK')
                WHERE c.tenant_id=:tenant_id AND c.warehouse_id=:warehouse_id AND c.id=:id AND c.kind='PTL'
                """, scope, v("id", id), "PTL assignment"));
    }

    int sweep(Scope scope, Long controller) {
        var args = v("controller", controller);
        var expired = db.rows("SELECT * FROM " + COMMAND + FILTER + "\n" + """
                AND controller_id=coalesce(cast(:controller AS bigint),controller_id)
                AND ((status='DISPATCHED' AND lease_until<=clock_timestamp())
                    OR (status='QUEUED' AND queue_until<=clock_timestamp()))
                ORDER BY id LIMIT 100
                """, scope, args);
        for (var command : expired) {
            long id = number(command, "id");
            boolean dispatched = "DISPATCHED".equals(command.get("status"));
            String code = dispatched ? "MISSING_ACK" : "QUEUE_EXPIRED";
            transition(scope, command, dispatched ? "OUTCOME_UNKNOWN" : "TIMED_OUT", code, Map.of());
            finding(scope, command.get("controller_id"), id, null, null, code, "expiry-" + id);
        }
        var stale = db.rows("""
                SELECT c.id AS controller_id,s.id AS session_id,s.last_heartbeat_at
                FROM automation.controller_status c JOIN automation.connection_session s
                    ON s.controller_id=c.id AND s.ended_at IS NULL
                WHERE c.tenant_id=:tenant_id AND c.warehouse_id=:warehouse_id AND c.connection_status='STALE'
                  AND c.id=coalesce(cast(:controller AS bigint),c.id)
                ORDER BY c.id LIMIT 100
                """, scope, args);
        for (var evidence : stale) {
            finding(scope, evidence.get("controller_id"), null, null, evidence.get("session_id"), "STALE_HEARTBEAT",
                    "heartbeat-" + evidence.get("session_id") + "-" + evidence.get("last_heartbeat_at"));
        }
        return expired.size() + stale.size();
    }
}
