package com.warehouseos.iam;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.warehouseos.foundation.CatalogNotFound;

@Component
@Profile("local")
public class ScopeDirectory {

    private final JdbcTemplate jdbc;

    ScopeDirectory(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Scope company(long companyId) {
        return require(jdbc.query("""
                SELECT tenant_id, id AS company_id, CAST(NULL AS bigint) AS warehouse_id
                FROM tenant.company_master WHERE id = ?
                """, (row, rowNumber) -> new Scope(row.getLong("tenant_id"), row.getLong("company_id"), null),
                companyId), "Company");
    }

    public Scope warehouse(long warehouseId) {
        return require(jdbc.query("""
                SELECT company.tenant_id, company.id AS company_id, warehouse.id AS warehouse_id
                FROM facility.warehouse_master warehouse
                JOIN tenant.company_master company ON company.id = warehouse.company_id
                WHERE warehouse.id = ?
                """, (row, rowNumber) -> new Scope(row.getLong("tenant_id"), row.getLong("company_id"),
                row.getLong("warehouse_id")), warehouseId), "Warehouse");
    }

    private Scope require(java.util.List<Scope> result, String label) {
        return result.stream().findFirst().orElseThrow(() -> new CatalogNotFound(label));
    }
}
