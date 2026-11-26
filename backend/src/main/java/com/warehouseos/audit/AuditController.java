package com.warehouseos.audit;

import java.time.OffsetDateTime;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.iam.Scope;
import com.warehouseos.iam.ScopeDirectory;
import com.warehouseos.iam.SessionAccess;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@RestController
@Profile("local")
@RequestMapping("/api/v1/audit")
public class AuditController {

    record Event(String id, String actorId, String action, String entityType, String entityId, String tenantId,
            String warehouseId, String correlationId, String occurredAt, JsonNode beforeValues,
            JsonNode afterValues) {
    }

    record SecurityEvent(String id, String actorId, String action, String tenantId, String warehouseId,
            String correlationId, String occurredAt) {
    }

    private static final String VISIBLE = """
            FROM audit.audit_event event
            JOIN audit.entity_change change ON change.event_id = event.id
            WHERE (CAST(? AS bigint) IS NULL OR event.warehouse_id = CAST(? AS bigint))
              AND (CAST(? AS bigint) IS NULL OR event.tenant_id = CAST(? AS bigint))
              AND (CAST(? AS uuid) IS NULL OR event.correlation_id = CAST(? AS uuid))
              AND (CAST(? AS text) IS NULL OR
                   (event.entity_type = 'item_master' AND event.entity_id = CAST(? AS bigint)) OR
                   (event.entity_type IN ('item_uom', 'item_packaging', 'item_dimension', 'item_barcode',
                        'item_warehouse', 'item_storage_rule')
                    AND COALESCE(change.after_values, change.before_values)->>'itemId' = CAST(? AS text)))
              AND EXISTS (SELECT 1 FROM iam.user_role grant_role
                JOIN iam.role_permission link ON link.role_id = grant_role.role_id
                JOIN iam.permission_master permission ON permission.id = link.permission_id
                WHERE grant_role.user_id = ? AND permission.code = 'audit.read'
                  AND (grant_role.scope = 'GLOBAL' OR (grant_role.tenant_id = event.tenant_id
                    AND (grant_role.warehouse_id IS NULL OR grant_role.warehouse_id = event.warehouse_id))))
            """;

    private final SessionAccess access;
    private final ScopeDirectory scopes;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    AuditController(SessionAccess access, ScopeDirectory scopes, JdbcTemplate jdbc, ObjectMapper json) {
        this.access = access;
        this.scopes = scopes;
        this.jdbc = jdbc;
        this.json = json;
    }

    @GetMapping("/events")
    @Transactional(readOnly = true)
    public ResultPage<Event> events(@Valid @ModelAttribute CatalogPagination pagination,
            @RequestParam(required = false) @Positive Long warehouseId,
            @RequestParam(required = false) @Positive Long tenantId,
            @RequestParam(required = false) @Positive Long masterItemId,
            @RequestParam(required = false) java.util.UUID correlationId) {
        access.withPermission(SessionAccess.READ_AUDIT);
        if (warehouseId != null) access.require(SessionAccess.READ_AUDIT, scopes.warehouse(warehouseId));
        if (tenantId != null && warehouseId == null) access.require(SessionAccess.READ_AUDIT, Scope.tenant(tenantId));
        if (masterItemId != null && tenantId == null) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "A tenantId is required for master item history.");
        }
        long actorId = access.actor().id();
        var page = pagination.toPageRequest();
        var items = jdbc.query("""
                SELECT event.*, change.before_values, change.after_values
                """ + VISIBLE + """
                ORDER BY event.occurred_at DESC, event.id DESC LIMIT ? OFFSET ?
                """, (row, rowNumber) -> new Event(row.getString("id"), row.getString("actor_id"),
                row.getString("action"), row.getString("entity_type"), row.getString("entity_id"),
                row.getString("tenant_id"), row.getString("warehouse_id"), row.getString("correlation_id"),
                row.getObject("occurred_at", OffsetDateTime.class).toInstant().toString(),
                snapshot(row.getString("before_values")), snapshot(row.getString("after_values"))),
                warehouseId, warehouseId, tenantId, tenantId, correlationId, correlationId, masterItemId, masterItemId, masterItemId,
                actorId, page.getPageSize(), page.getOffset());
        long total = jdbc.queryForObject("SELECT count(*) " + VISIBLE, Long.class, warehouseId, warehouseId,
                tenantId, tenantId, correlationId, correlationId, masterItemId, masterItemId, masterItemId, actorId);
        return ResultPage.of(items, page, total);
    }

    @GetMapping("/security")
    @Transactional(readOnly = true)
    public ResultPage<SecurityEvent> security(@Valid @ModelAttribute CatalogPagination pagination) {
        access.require(SessionAccess.READ_AUDIT, Scope.global());
        var page = pagination.toPageRequest();
        var items = jdbc.query("""
                SELECT id, actor_id, action, tenant_id, warehouse_id, correlation_id, occurred_at
                FROM audit.security_event ORDER BY occurred_at DESC, id DESC LIMIT ? OFFSET ?
                """, (row, rowNumber) -> new SecurityEvent(row.getString("id"), row.getString("actor_id"),
                row.getString("action"), row.getString("tenant_id"), row.getString("warehouse_id"),
                row.getString("correlation_id"),
                row.getObject("occurred_at", OffsetDateTime.class).toInstant().toString()),
                page.getPageSize(), page.getOffset());
        long total = jdbc.queryForObject("SELECT count(*) FROM audit.security_event", Long.class);
        return ResultPage.of(items, page, total);
    }

    private JsonNode snapshot(String value) {
        return value == null ? null : json.readTree(value);
    }
}
