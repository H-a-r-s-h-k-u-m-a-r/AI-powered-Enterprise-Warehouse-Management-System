package com.warehouseos.automation;

import java.util.List;
import java.util.Map;

import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;

import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
public class AutomationRegistry {
    static final String CONTROLLER = "automation.controller";
    static final String STATION = "automation.station";
    static final String ADDRESS = "automation.device_address";
    static final String ROUTE = "automation.routing_rule";
    static final String CONFIG = "automation.adapter_configuration";
    static final String STATUS = "ENABLED|DISABLED|MAINTENANCE";
    static final String CODE = "[A-Z0-9][A-Z0-9_-]{0,39}";
    static final String FILTER = " WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id";

    record Controller(@NotNull @Pattern(regexp=CODE) String code,
                      @NotNull @Pattern(regexp="PTL|CONVEYOR|SORTER|PRINTER|SCANNER|GENERIC") String kind,
                      @NotNull @Pattern(regexp=STATUS) String status, @Positive Long serviceAccountId,
                      @Min(2) @Max(300) int heartbeatSeconds, @Min(2) @Max(300) int acknowledgementSeconds,
                      @Min(10) @Max(3600) int queueSeconds) {}
    record Station(@Positive long controllerId, @NotNull @Pattern(regexp=CODE) String code,
                   @Positive Long zoneId, @Positive Long locationId) {}
    record Address(@Positive long stationId, @NotNull @Pattern(regexp=CODE) String address) {}
    record Route(@Positive long addressId, @NotBlank @Size(max=60) String destinationCode) {}
    record Status(@NotNull @Pattern(regexp=STATUS) String status) {}
    public record Timing(@NotNull @Min(2) @Max(300) Integer heartbeatSeconds,
                         @NotNull @Min(2) @Max(300) Integer acknowledgementSeconds,
                         @NotNull @Min(10) @Max(3600) Integer queueSeconds) {}

    private final OpsDatabase db;

    AutomationRegistry(OpsDatabase db) {
        this.db = db;
    }

    Scope lock(long tenant, long warehouse, String permission) {
        var scope = db.scope(tenant, warehouse, permission);
        db.lock(scope);
        return scope;
    }

    Map<String,Object> stamp(Map<String,Object> values) {
        values.put("actor_id", db.actor());
        values.put("correlation_id", db.correlation());
        return values;
    }

    @Transactional
    public Map<String,Object> controller(long tenant, long warehouse, Long id, String version, Controller input) {
        var scope = lock(tenant, warehouse, "automation.manage");
        verifyAccount(scope, input.serviceAccountId());
        var values = v("status", input.status(), "service_account_id", input.serviceAccountId());
        Map<String,Object> prior = null;
        Map<String,Object> saved;
        if (id == null) {
            if (db.count("SELECT count(*) FROM " + CONTROLLER + FILTER + " AND code=:code", scope, v("code", input.code())) != 0) {
                throw conflict("Controller code is already registered.");
            }
            values.putAll(v("code", input.code(), "kind", input.kind()));
            saved = db.insert(CONTROLLER, scope, stamp(values));
        } else {
            prior = db.find(CONTROLLER, scope, id);
            match(version, number(prior, "version"));
            if (!input.code().equals(prior.get("code")) || !input.kind().equals(prior.get("kind"))) {
                throw invalid("Controller code and kind are permanent identifiers.");
            }
            saved = db.revise(CONTROLLER, scope, prior, values);
            if (!"ENABLED".equals(input.status()) || !java.util.Objects.equals(prior.get("service_account_id"), input.serviceAccountId())) {
                db.execute("UPDATE automation.connection_session SET ended_at=clock_timestamp()"
                        + FILTER + " AND controller_id=:controller AND ended_at IS NULL", scope, v("controller", id));
            }
        }
        db.insert(CONFIG, scope, stamp(v("controller_id", saved.get("id"), "revision", saved.get("version"),
                "heartbeat_seconds", input.heartbeatSeconds(), "acknowledgement_seconds", input.acknowledgementSeconds(),
                "queue_seconds", input.queueSeconds())));
        db.audit(id == null ? "REGISTER" : "REVISE", "automation_controller", scope, prior, saved);
        return present(db.find("automation.controller_status", scope, number(saved, "id")));
    }

    @Transactional(readOnly=true)
    public void validateTimingDraft(long tenant,long warehouse,long id) {
        db.find(CONTROLLER, db.scope(tenant, warehouse, "automation.manage"), id);
    }

    @Transactional
    public Map<String,Object> publishTimingDraft(long tenant,long warehouse,long id,String version,Timing input) {
        var scope = lock(tenant, warehouse, "automation.manage");
        var prior = db.find("automation.controller_status", scope, id);
        match(version, number(prior, "version"));
        if (db.count("""
                SELECT count(*) FROM automation.connection_session WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND controller_id=:id AND ended_at IS NULL
                """, scope, v("id", id)) != 0 || db.count("""
                SELECT count(*) FROM automation.command WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND controller_id=:id AND status IN ('CREATED','QUEUED','DISPATCHED','ACKNOWLEDGED','OUTCOME_UNKNOWN')
                """, scope, v("id", id)) != 0) {
            throw conflict("Disconnect the controller and resolve active or uncertain commands before activation.");
        }
        Long account = prior.get("service_account_id") == null ? null : number(prior, "service_account_id");
        var changed = controller(tenant, warehouse, id, version,
                new Controller((String) prior.get("code"), (String) prior.get("kind"), (String) prior.get("status"), account,
                    input.heartbeatSeconds(), input.acknowledgementSeconds(), input.queueSeconds()));
        changed.put("revision", changed.get("version"));
        return changed;
    }

    private void verifyAccount(Scope scope, Long account) {
        if (account == null) return;
        if (db.count("""
                SELECT count(*) FROM iam.service_account sa JOIN iam.user_profile u ON u.id=sa.user_id
                JOIN iam.user_warehouse m ON m.user_id=u.id
                WHERE sa.id=:account AND sa.enabled AND u.enabled AND m.tenant_id=:tenant_id AND m.warehouse_id=:warehouse_id
                """, scope, v("account", account)) != 1) {
            throw invalid("Select an enabled service account assigned to this warehouse.");
        }
    }

    @Transactional
    public Map<String,Object> station(long tenant, long warehouse, Station input) {
        var scope = lock(tenant, warehouse, "automation.manage");
        var controller = db.find(CONTROLLER, scope, input.controllerId());
        if (input.zoneId() != null && db.count("""
                SELECT count(*) FROM facility.warehouse_zone WHERE warehouse_id=:warehouse_id AND id=:zone
                """, scope, v("zone", input.zoneId())) != 1) throw invalid("Select a zone within this warehouse.");
        if (input.locationId() != null && db.count("""
                SELECT count(*) FROM facility.location_master WHERE warehouse_id=:warehouse_id AND zone_id=:zone AND id=:location
                """, scope, v("zone", input.zoneId(), "location", input.locationId())) != 1) {
            throw invalid("Select a location inside the station's warehouse zone.");
        }
        if ("PTL".equals(controller.get("kind")) && input.locationId() == null) {
            throw invalid("A picking station requires a mapped source location.");
        }
        if (db.count("SELECT count(*) FROM " + STATION + FILTER + " AND code=:code", scope, v("code", input.code())) > 0) {
            throw conflict("Station code is already registered.");
        }
        return add(STATION, "automation_station", scope, v("controller_id", input.controllerId(), "code", input.code(),
                "zone_id", input.zoneId(), "location_id", input.locationId(), "status", "ENABLED"));
    }

    @Transactional
    public Map<String,Object> status(long tenant, long warehouse, long id, String version, Status input) {
        var scope = lock(tenant, warehouse, "automation.manage");
        var prior = db.find(STATION, scope, id);
        match(version, number(prior, "version"));
        var saved = db.revise(STATION, scope, prior, v("status", input.status()));
        db.audit("REVISE", "automation_station", scope, prior, saved);
        return present(saved);
    }

    @Transactional
    public Map<String,Object> address(long tenant, long warehouse, Address input) {
        var scope = lock(tenant, warehouse, "automation.manage");
        var station = db.find(STATION, scope, input.stationId());
        if (db.count("SELECT count(*) FROM " + ADDRESS + FILTER + " AND controller_id=:controller AND address=:address",
                scope, v("controller", station.get("controller_id"), "address", input.address())) > 0) {
            throw conflict("Address is already registered on this controller.");
        }
        return add(ADDRESS, "automation_address", scope, v("controller_id", station.get("controller_id"),
                "station_id", input.stationId(), "address", input.address()));
    }

    @Transactional
    public Map<String,Object> route(long tenant, long warehouse, Route input) {
        var scope = lock(tenant, warehouse, "automation.manage");
        var target = target(scope, input.addressId(), "SORTER");
        String destination = input.destinationCode().strip();
        if (db.count("SELECT count(*) FROM " + ROUTE + FILTER + " AND destination_code=:code", scope, v("code", destination)) > 0) {
            throw conflict("A rule already exists for this destination.");
        }
        return add(ROUTE, "automation_route", scope, v("controller_id", target.get("controller_id"),
                "station_id", target.get("station_id"), "address_id", input.addressId(), "destination_code", destination));
    }

    Map<String,Object> target(Scope scope, long address, String kind) {
        return db.one("""
                SELECT a.id,a.controller_id,a.station_id,a.address,s.location_id,c.version,
                       cfg.queue_seconds,cfg.acknowledgement_seconds
                FROM automation.device_address a JOIN automation.station s ON s.id=a.station_id
                JOIN automation.controller c ON c.id=a.controller_id JOIN automation.adapter_configuration cfg
                     ON cfg.controller_id=c.id AND cfg.revision=c.version
                WHERE a.tenant_id=:tenant_id AND a.warehouse_id=:warehouse_id AND a.id=:id
                  AND s.status='ENABLED' AND c.status='ENABLED' AND c.kind=:kind
                """, scope, v("id", address, "kind", kind), "Enabled automation address");
    }

    private Map<String,Object> add(String table, String entity, Scope scope, Map<String,Object> values) {
        var saved = db.insert(table, scope, stamp(values));
        db.audit("REGISTER", entity, scope, null, saved);
        return present(saved);
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> list(long tenant, long warehouse, String collection, long after) {
        String table = switch (collection) {
            case "controllers" -> "automation.controller_dashboard";
            case "configurations" -> CONFIG;
            case "stations" -> STATION;
            case "addresses" -> ADDRESS;
            case "routes" -> ROUTE;
            case "sessions" -> """
                    (SELECT id,tenant_id,warehouse_id,controller_id,last_heartbeat_at,ended_at,
                     actor_id,correlation_id,created_at FROM automation.connection_session) s
                    """;
            case "commands" -> "automation.command";
            case "attempts" -> "automation.command_attempt";
            case "heartbeats" -> "automation.heartbeat_history";
            case "acknowledgements" -> "automation.acknowledgement";
            case "events" -> """
                    (SELECT id,tenant_id,warehouse_id,controller_id,session_id,command_id,kind,status,
                     quantity,reason_code,correlation_id,created_at FROM automation.device_event) e
                    """;
            case "exceptions" -> "automation.exception";
            case "prints" -> "automation.print_request";
            case "history" -> "automation.command_history";
            default -> throw invalid("Unknown automation collection.");
        };
        var scope = db.scope(tenant, warehouse, "exceptions".equals(collection) ? "automation.diagnose" : "automation.read");
        return db.rows("SELECT * FROM " + table + FILTER + " AND id>:cursor ORDER BY id LIMIT 100",
                scope, v("cursor", after)).stream().map(OpsDatabase::present).toList();
    }

    @Transactional(readOnly=true, timeout=4)
    public Map<String,Object> summary(long tenant, long warehouse, String kind) {
        String table = switch (kind) {
            case "status" -> "automation.controller_dashboard";
            case "heartbeats" -> "automation.heartbeat_history";
            case "pending" -> "automation.command";
            case "missing-acks", "exceptions" -> "automation.diagnostic_evidence";
            default -> throw invalid("Unknown automation summary.");
        };
        String filter = switch (kind) {
            case "missing-acks" -> " AND code='MISSING_ACK'";
            case "pending" -> " AND status IN ('QUEUED','DISPATCHED','ACKNOWLEDGED','OUTCOME_UNKNOWN')"
                    + " AND (kind<>'PRINT' OR status<>'ACKNOWLEDGED')";
            default -> "";
        };
        var scope = db.scope(tenant, warehouse,
                "automation.diagnostic_evidence".equals(table) ? "automation.diagnose" : "automation.read");
        return v("items", db.rows("SELECT * FROM " + table + FILTER + filter + " ORDER BY id DESC LIMIT 5",
                scope, Map.of()).stream().map(OpsDatabase::present).toList());
    }
}
