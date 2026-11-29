package com.warehouseos.inbound;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.iam.SessionAccess;

@RestController
@Profile("local")
class InboundWarehouseController {
    record Choice(String id, String tenantId, String tenantName, String code, String name) {}

    private static final String FROM = """
            FROM facility.warehouse_master w JOIN tenant.company_master c ON c.id = w.company_id
            JOIN tenant.tenant_master tenant ON tenant.id = c.tenant_id
            WHERE strpos(lower(concat_ws(' ', w.name, w.code, tenant.name)), lower(?)) > 0
              AND EXISTS (
                  SELECT 1 FROM iam.user_role grant_role JOIN iam.role_permission link ON link.role_id = grant_role.role_id
                  JOIN iam.permission_master p ON p.id = link.permission_id
                  WHERE grant_role.user_id = ? AND (CASE CAST(? AS text) WHEN 'inventory' THEN p.code LIKE 'inventory.%'
                    WHEN 'outbound' THEN p.code LIKE 'outbound.%'
                    WHEN 'waves' THEN p.code LIKE 'wave.%'
                    WHEN 'execution' THEN p.code LIKE 'execution.%'
                    WHEN 'shipping' THEN p.code LIKE 'shipping.%'
                    WHEN 'console' THEN p.code LIKE 'console.%'
                    WHEN 'integration' THEN p.code LIKE 'integration.%'
                    WHEN 'copilot' THEN p.code LIKE 'ai.%'
                    WHEN 'support' THEN p.code='support.read'
                    WHEN 'recovery' THEN p.code='recovery.read'
                    WHEN 'prediction' THEN p.code='prediction.read'
                    WHEN 'automation' THEN p.code='automation.read'
                    ELSE p.code IN ('inbound.read','receiving.execute','quality.read','inventory.read','putaway.read','inbound.policy.write') END)
                    AND (grant_role.scope = 'GLOBAL' OR (grant_role.tenant_id = c.tenant_id
                        AND (grant_role.warehouse_id IS NULL OR grant_role.warehouse_id = w.id))))
            """;
    private final JdbcTemplate jdbc;
    private final SessionAccess access;

    InboundWarehouseController(JdbcTemplate jdbc, SessionAccess access) {
        this.jdbc = jdbc;
        this.access = access;
    }

    @GetMapping({"/api/v1/inbound/warehouses", "/api/v1/inventory/warehouses", "/api/v1/outbound/warehouses",
            "/api/v1/waves/warehouses", "/api/v1/execution/warehouses", "/api/v1/shipping/warehouses",
            "/api/v1/console/warehouses","/api/v1/integration/warehouses","/api/v1/copilot/warehouses","/api/v1/support/warehouses",
            "/api/v1/recovery/warehouses","/api/v1/prediction/warehouses","/api/v1/automation/warehouses"})
    @Transactional(readOnly = true)
    public ResultPage<Choice> warehouses(@Valid @ModelAttribute CatalogPagination pagination,
            @RequestParam(defaultValue = "") @Size(max = 100) String q, jakarta.servlet.http.HttpServletRequest request) {
        String uri = request.getRequestURI();
        int separator = uri.lastIndexOf('/');
        String area = uri.substring(uri.lastIndexOf('/',separator-1)+1,separator);
        String permissionPrefix = switch (area) {
            case "waves" -> "wave.";
            case "copilot" -> "ai.";
            default -> area + ".";
        };
        var inboundPermissions = java.util.Set.of("inbound.read", "receiving.execute", "quality.read",
                "inventory.read", "putaway.read", "inbound.policy.write");
        if (access.grants().stream().noneMatch(grant -> "inbound".equals(area) ? inboundPermissions.contains(grant.permission())
                : grant.permission().startsWith(permissionPrefix))) {
            throw new AccessDeniedException("This identity has no operating warehouse scope.");
        }
        var page = pagination.toPageRequest();
        long actor = access.actor().id();
        long total = jdbc.queryForObject("SELECT count(*) " + FROM, Long.class, q, actor, area);
        var items = jdbc.query("""
                SELECT w.id, w.code, w.name, tenant.id AS tenant_id, tenant.name AS tenant_name
                """ + FROM + " ORDER BY tenant.code, w.code, w.id LIMIT ? OFFSET ?",
                (row, number) -> new Choice(row.getString("id"), row.getString("tenant_id"),
                        row.getString("tenant_name"), row.getString("code"), row.getString("name")),
                q, actor, area, page.getPageSize(), page.getOffset());
        return ResultPage.of(items, page, total);
    }
}
