package com.warehouseos.inbound;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import com.warehouseos.audit.AuditLog;
import com.warehouseos.audit.CorrelationFilter;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.iam.Scope;
import com.warehouseos.iam.ScopeDirectory;
import com.warehouseos.iam.SessionAccess;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Repository
@Profile("local")
public class OpsDatabase {
    static final String INBOUND_READ = "inbound.read";
    static final String INBOUND_WRITE = "inbound.write";
    static final String POLICY_WRITE = "inbound.policy.write";
    static final String RECEIVE = "receiving.execute";
    public static final String INVENTORY_READ = "inventory.read";
    static final String QUALITY_READ = "quality.read";
    static final String QUALITY_EXECUTE = "quality.execute";
    static final String PUTAWAY_READ = "putaway.read";
    static final String PUTAWAY_EXECUTE = "putaway.execute";

    private final NamedParameterJdbcTemplate jdbc;
    private final ScopeDirectory scopes;
    private final SessionAccess access;
    private final AuditLog audit;
    private final HttpServletRequest request;
    private final ObjectMapper json;

    OpsDatabase(NamedParameterJdbcTemplate jdbc, ScopeDirectory scopes, SessionAccess access, AuditLog audit,
            HttpServletRequest request, ObjectMapper json) {
        this.jdbc = jdbc;
        this.scopes = scopes;
        this.access = access;
        this.audit = audit;
        this.request = request;
        this.json = json;
    }

    public Scope scope(long tenantId, long warehouseId, String permission) {
        access.require(permission, new Scope(tenantId, null, warehouseId));
        var scope = scopes.warehouse(warehouseId);
        if (!scope.tenantId().equals(tenantId)) throw new CatalogNotFound("Warehouse in this tenant");
        return scope;
    }

    public boolean can(Scope scope, String permission) {
        return access.can(permission, scope);
    }

    public void lock(Scope scope) {
        execute("""
                INSERT INTO config.operating_warehouse (tenant_id, warehouse_id, company_id)
                VALUES (:tenant_id, :warehouse_id, :company_id)
                ON CONFLICT (tenant_id, warehouse_id) DO NOTHING
                """, scope, v("company_id", scope.companyId()));
        one("""
                SELECT warehouse_id FROM config.operating_warehouse
                WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id FOR NO KEY UPDATE
                """, scope, Map.of(), "Operating warehouse");
    }

    public List<Map<String, Object>> rows(String sql, Scope scope, Map<String, ?> fields) {
        return jdbc.queryForList(sql, bindings(scope, fields));
    }

    public Map<String, Object> optional(String sql, Scope scope, Map<String, ?> fields) {
        return rows(sql, scope, fields).stream().findFirst().orElse(null);
    }

    public Map<String, Object> one(String sql, Scope scope, Map<String, ?> fields, String resource) {
        var result = optional(sql, scope, fields);
        if (result == null) throw new CatalogNotFound(resource);
        return result;
    }

    public int execute(String sql, Scope scope, Map<String, ?> fields) {
        return jdbc.update(sql, bindings(scope, fields));
    }

    public long count(String sql, Scope scope, Map<String, ?> fields) {
        return jdbc.queryForObject(sql, bindings(scope, fields), Long.class);
    }

    public Map<String, Object> insert(String table, Scope scope, Map<String, ?> fields) {
        var args = bindings(scope, fields);
        String columns = String.join(", ", args.keySet());
        String values = args.keySet().stream().map(name -> ":" + name).collect(Collectors.joining(", "));
        return jdbc.queryForMap("INSERT INTO " + table + " (" + columns + ") VALUES (" + values + ") RETURNING *", args);
    }

    public Map<String, Object> find(String table, Scope scope, long id) {
        return one("SELECT * FROM " + table + " WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id AND id = :id",
                scope, v("id", id), "Operational record");
    }

    public Map<String, Object> revise(String table, Scope scope, Map<String, Object> previous, Map<String, ?> changed) {
        long id = number(previous, "id");
        var args = v("id", id, "version", number(previous, "version"));
        args.putAll(changed);
        String assignments = changed.keySet().stream().map(name -> name + " = :" + name).collect(Collectors.joining(", "));
        var next = optional("UPDATE " + table + " SET " + assignments + ", version = version + 1"
                + " WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id AND id = :id AND version = :version RETURNING *",
                scope, args);
        if (next == null) throw stale();
        return next;
    }

    public void audit(String action, String entity, Scope scope, Map<String, Object> before, Map<String, Object> after) {
        long id = number(after != null ? after : before, "id");
        audit.change(action, entity, id, scope, before == null ? null : present(before), after == null ? null : present(after));
    }

    public long actor() {
        return access.actor().id();
    }

    public UUID correlation() {
        return (UUID) request.getAttribute(CorrelationFilter.HEADER);
    }

    public void event(String type, String aggregate, Scope scope, long id, Map<String, Object> payload) {
        execute("""
                INSERT INTO event.outbox_event
                    (tenant_id, warehouse_id, event_type, aggregate_type, aggregate_id, correlation_id, payload)
                VALUES (:tenant_id, :warehouse_id, :type, :aggregate, :id, :correlation, CAST(:payload AS jsonb))
                """, scope, v("type", type, "aggregate", aggregate, "id", id, "correlation", correlation(),
                "payload", json.writeValueAsString(present(payload))));
    }

    public JsonNode replay(Scope scope, String operation, String key, Object input, Supplier<Map<String, Object>> command) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,120}")) {
            throw invalid("Supply an Idempotency-Key using 1 to 120 letters, digits or . _ : - characters.");
        }
        String digest = fingerprint(input);
        var args = v("operation", operation, "key", key);
        var existing = optional("""
                SELECT fingerprint, response::text AS response FROM event.operation_key
                WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id AND operation = :operation AND request_key = :key
                """, scope, args);
        if (existing != null) {
            if (!digest.equals(existing.get("fingerprint"))) throw conflict("This idempotency key identifies a different request.");
            return json.readTree((String) existing.get("response"));
        }
        var result = command.get();
        String response = json.writeValueAsString(present(result));
        args.put("fingerprint", digest);
        args.put("response", response);
        execute("""
                INSERT INTO event.operation_key (tenant_id, warehouse_id, operation, request_key, fingerprint, response)
                VALUES (:tenant_id, :warehouse_id, :operation, :key, :fingerprint, CAST(:response AS jsonb))
                """, scope, args);
        return json.readTree(response);
    }

    private String fingerprint(Object input) {
        try {
            byte[] canonical = json.writeValueAsString(input).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public static void match(String expected, long version) {
        if (expected == null) throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED, "Supply the current If-Match value.");
        if (!expected.equals("\"" + version + "\"")) throw stale();
    }

    private static ResponseStatusException stale() {
        return new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "This record changed. Reload it and retry.");
    }

    public static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    public static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    public static long number(Map<String, Object> row, String field) {
        return ((Number) row.get(field)).longValue();
    }

    public static BigDecimal decimal(Map<String, Object> row, String field) {
        return (BigDecimal) row.get(field);
    }

    public static Map<String, Object> present(Map<String, Object> row) {
        var result = new LinkedHashMap<String, Object>();
        row.forEach((name, value) -> result.put(name, switch (value) {
            case Long integer -> integer.toString();
            case BigDecimal decimal -> decimal.stripTrailingZeros().toPlainString();
            case java.sql.Date date -> date.toLocalDate().toString();
            case java.sql.Timestamp timestamp -> timestamp.toInstant().toString();
            case null, default -> value;
        }));
        return result;
    }

    public static Map<String, Object> v(Object... entries) {
        var args = new LinkedHashMap<String, Object>();
        for (int index = 0; index < entries.length; index += 2) {
            args.put((String) entries[index], entries[index + 1]);
        }
        return args;
    }

    private static Map<String, Object> bindings(Scope scope, Map<String, ?> fields) {
        var args = v("tenant_id", scope.tenantId(), "warehouse_id", scope.warehouseId());
        args.putAll(fields);
        return args;
    }
}
