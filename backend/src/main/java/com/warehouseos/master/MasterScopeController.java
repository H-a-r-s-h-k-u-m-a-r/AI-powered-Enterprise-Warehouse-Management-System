package com.warehouseos.master;

import java.util.List;

import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.warehouseos.iam.SessionAccess;
import com.warehouseos.iam.Scope;
import com.warehouseos.iam.ScopeDirectory;
import com.warehouseos.foundation.CatalogNotFound;

@RestController
@Profile("local")
class MasterScopeController {
    record TenantChoice(String id, String code, String name) {}
    record WarehouseChoice(String id, String code, String name) {}

    private final SessionAccess access;
    private final JdbcTemplate jdbc;
    private final ScopeDirectory scopes;

    MasterScopeController(SessionAccess access, JdbcTemplate jdbc, ScopeDirectory scopes) {
        this.access = access;
        this.jdbc = jdbc;
        this.scopes = scopes;
    }

    @GetMapping("/api/v1/master/tenants")
    public List<TenantChoice> tenants() {
        if (access.grants().stream().noneMatch(grant -> grant.permission().startsWith("master."))) {
            throw new AccessDeniedException("This identity has no master data permissions.");
        }
        return jdbc.query("""
                SELECT tenant.id, tenant.code, tenant.name
                FROM tenant.tenant_master tenant
                WHERE EXISTS (
                    SELECT 1 FROM iam.user_role grant_role
                    JOIN iam.role_permission link ON link.role_id = grant_role.role_id
                    JOIN iam.permission_master permission ON permission.id = link.permission_id
                    WHERE grant_role.user_id = ? AND permission.code LIKE 'master.%'
                      AND (grant_role.scope = 'GLOBAL' OR grant_role.tenant_id = tenant.id)
                )
                ORDER BY tenant.code, tenant.id
                """, (row, number) -> new TenantChoice(row.getString("id"), row.getString("code"),
                row.getString("name")), access.actor().id());
    }

    @GetMapping("/api/v1/master/tenants/{tenantId}/warehouse-choices")
    public List<WarehouseChoice> warehouses(@PathVariable @Positive long tenantId) {
        var grants = access.grants().stream().filter(grant ->
                (grant.permission().equals("master.warehouse.read") || grant.permission().equals("master.item.read"))
                && (grant.tenantId() == null || grant.tenantId().equals(tenantId))).toList();
        if (grants.isEmpty()) throw new AccessDeniedException("This identity has no warehouse access in this tenant.");
        return jdbc.query("""
                SELECT warehouse.id, warehouse.code, warehouse.name
                  FROM facility.warehouse_master warehouse
                  JOIN tenant.company_master company ON company.id = warehouse.company_id
                 WHERE company.tenant_id = ? AND EXISTS (
                    SELECT 1 FROM iam.user_role grant_role
                    JOIN iam.role_permission link ON link.role_id = grant_role.role_id
                    JOIN iam.permission_master permission ON permission.id = link.permission_id
                    WHERE grant_role.user_id = ? AND (
                       permission.code = 'master.warehouse.read' OR
                       permission.code = 'master.item.read' AND grant_role.scope = 'WAREHOUSE'
                    ) AND (grant_role.scope = 'GLOBAL' OR
                        grant_role.tenant_id = company.tenant_id AND
                        (grant_role.warehouse_id IS NULL OR grant_role.warehouse_id = warehouse.id))
                 ) ORDER BY warehouse.code, warehouse.id
                """, (row, number) -> new WarehouseChoice(row.getString("id"), row.getString("code"),
                row.getString("name")), tenantId, access.actor().id());
    }

    @GetMapping("/api/v1/master/tenants/{tenantId}/warehouse-choices/{warehouseId}/zones")
    public List<WarehouseChoice> zones(@PathVariable @Positive long tenantId, @PathVariable @Positive long warehouseId) {
        access.require("master.warehouse.read", new Scope(tenantId, null, warehouseId));
        if (!scopes.warehouse(warehouseId).tenantId().equals(tenantId)) throw new CatalogNotFound("Warehouse in this tenant");
        return jdbc.query("""
                SELECT id, code, name FROM facility.warehouse_zone WHERE warehouse_id = ? ORDER BY code, id
                """, (row, number) -> new WarehouseChoice(row.getString("id"), row.getString("code"),
                row.getString("name")), warehouseId);
    }
}
