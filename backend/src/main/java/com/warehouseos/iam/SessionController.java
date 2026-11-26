package com.warehouseos.iam;

import java.util.List;

import jakarta.validation.Valid;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;

@RestController
@Profile("local")
@RequestMapping("/api/v1/me")
public class SessionController {

    record GrantView(String permission, String tenantId, String companyId, String warehouseId) {
    }

    record Session(String id, String displayName, List<GrantView> grants, boolean testDatabase) {
    }

    record WarehouseChoice(String tenantId, String tenantName, String companyId, String companyName,
            String id, String code, String name) {
    }

    private static final String WAREHOUSES = """
            FROM facility.warehouse_master warehouse
            JOIN tenant.company_master company ON company.id = warehouse.company_id
            JOIN tenant.tenant_master tenant ON tenant.id = company.tenant_id
            WHERE EXISTS (SELECT 1 FROM iam.user_role grant_role
                JOIN iam.role_permission link ON link.role_id = grant_role.role_id
                JOIN iam.permission_master permission ON permission.id = link.permission_id
                WHERE grant_role.user_id = ? AND permission.code = 'catalog.read'
                  AND (grant_role.scope = 'GLOBAL' OR (grant_role.tenant_id = tenant.id
                      AND (grant_role.warehouse_id IS NULL OR grant_role.warehouse_id = warehouse.id))))
            """;

    private final SessionAccess access;
    private final JdbcTemplate jdbc;

    SessionController(SessionAccess access, JdbcTemplate jdbc) {
        this.access = access;
        this.jdbc = jdbc;
    }

    @GetMapping
    Session session() {
        var actor = access.actor();
        return new Session(Long.toString(actor.id()), actor.displayName(),
                access.grants().stream().map(grant -> new GrantView(grant.permission(),
                        id(grant.tenantId()), id(grant.companyId()), id(grant.warehouseId()))).toList(),
                Boolean.TRUE.equals(jdbc.queryForObject("SELECT current_database() = 'warehouse_os_test'",
                        Boolean.class)));
    }

    @GetMapping("/warehouses")
    @Transactional(readOnly = true)
    public ResultPage<WarehouseChoice> warehouses(@Valid @ModelAttribute CatalogPagination pagination) {
        access.withPermission(SessionAccess.READ_CATALOG);
        var page = pagination.toPageRequest();
        long userId = access.actor().id();
        var items = jdbc.query("""
                SELECT tenant.id AS tenant_id, tenant.name AS tenant_name,
                       company.id AS company_id, company.name AS company_name, warehouse.id, warehouse.code, warehouse.name
                """ + WAREHOUSES + " ORDER BY tenant.code, company.code, warehouse.code, warehouse.id LIMIT ? OFFSET ?",
                (row, rowNumber) -> new WarehouseChoice(row.getString("tenant_id"), row.getString("tenant_name"),
                        row.getString("company_id"), row.getString("company_name"), row.getString("id"),
                        row.getString("code"), row.getString("name")), userId, page.getPageSize(), page.getOffset());
        long total = jdbc.queryForObject("SELECT count(*) " + WAREHOUSES, Long.class, userId);
        return ResultPage.of(items, page, total);
    }

    private String id(Long value) {
        return value == null ? null : value.toString();
    }
}
