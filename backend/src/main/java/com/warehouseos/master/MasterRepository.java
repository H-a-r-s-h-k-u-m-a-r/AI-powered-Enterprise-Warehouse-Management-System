package com.warehouseos.master;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.List;
import java.util.stream.Collectors;

import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import com.warehouseos.foundation.ResultPage;

@Repository
@Profile("local")
class MasterRepository {
    private final NamedParameterJdbcTemplate jdbc;

    MasterRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    boolean tenantExists(long tenantId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM tenant.tenant_master WHERE id = :id)", Map.of("id", tenantId),
                Boolean.class));
    }

    void lockPartnerDirectory(long tenantId) {
        jdbc.queryForObject("SELECT id FROM tenant.tenant_master WHERE id = :id FOR NO KEY UPDATE",
                Map.of("id", tenantId), Long.class);
    }

    ResultPage<MasterResponse> list(MasterResource resource, MasterKey key, PageRequest page, String query,
            String status, String sort, boolean descending, Long warehouseContext) {
        var args = scopeArgs(key);
        String where = scopeWhere(key);
        if (warehouseContext != null) {
            args.put("warehouse_context", warehouseContext);
            where += " AND " + visibleItems();
        }
        if (status != null) {
            where += " AND status = :status";
            args.put("status", status);
        }
        if (query != null && !query.isBlank()) {
            where += resource.search.stream().map(column -> "strpos(lower(" + column + "), lower(:query)) > 0")
                    .collect(Collectors.joining(" OR ", " AND (", ")"));
            args.put("query", query.strip());
        }
        String from = " FROM master." + resource.table + " WHERE " + where;
        long total = jdbc.queryForObject("SELECT count(*)" + from, args, Long.class);
        args.put("limit", page.getPageSize());
        args.put("offset", page.getOffset());
        var items = jdbc.query("SELECT *" + from + " ORDER BY " + resource.sortColumn(sort)
                + (descending ? " DESC" : " ASC") + ", id LIMIT :limit OFFSET :offset",
                args, (row, number) -> read(resource, row).response(resource));
        return ResultPage.of(items, page, total);
    }

    Optional<MasterRecord> find(MasterResource resource, MasterKey key, long id, boolean lock) {
        return find(resource, key, id, lock, null);
    }

    Optional<MasterRecord> find(MasterResource resource, MasterKey key, long id, boolean lock, Long warehouseContext) {
        var args = scopeArgs(key);
        args.put("id", id);
        if (warehouseContext != null) args.put("warehouse_context", warehouseContext);
        return jdbc.query("SELECT * FROM master." + resource.table + " WHERE " + scopeWhere(key)
                        + " AND id = :id" + (warehouseContext == null ? "" : " AND " + visibleItems())
                        + (lock ? " FOR UPDATE" : ""),
                args, (row, number) -> read(resource, row)).stream().findFirst();
    }

    private static String visibleItems() {
        return """
                EXISTS (SELECT 1 FROM master.item_warehouse assignment
                         WHERE assignment.tenant_id = item_master.tenant_id AND assignment.item_id = item_master.id
                           AND assignment.warehouse_id = :warehouse_context AND assignment.status = 'ACTIVE')
                """;
    }

    boolean hasZone(long warehouseId, long zoneId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM facility.warehouse_zone WHERE warehouse_id = :warehouse AND id = :zone)
                """, Map.of("warehouse", warehouseId, "zone", zoneId), Boolean.class));
    }

    boolean exists(MasterResource resource, MasterKey key, Map<String, Object> matching) {
        var args = scopeArgs(key);
        args.putAll(matching);
        String conditions = matching.keySet().stream().map(col -> col + " = :" + col)
                .collect(Collectors.joining(" AND "));
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM master."
                + resource.table + " WHERE " + scopeWhere(key)
                + (conditions.isEmpty() ? "" : " AND " + conditions) + ")", args, Boolean.class));
    }

    List<MasterRecord> active(MasterResource resource, MasterKey key) {
        return jdbc.query("SELECT * FROM master." + resource.table + " WHERE " + scopeWhere(key)
                + " AND status = 'ACTIVE'", scopeArgs(key), (row, number) -> read(resource, row));
    }

    MasterRecord insert(MasterResource resource, MasterKey key, String status, Map<String, Object> values,
            Long companyId) {
        var args = scopeArgs(key);
        if (companyId != null) args.put("company_id", companyId);
        args.put("status", status);
        for (var field : resource.fields) args.put(field.column(), values.get(field.key()));
        String columns = String.join(", ", args.keySet());
        String bindings = args.keySet().stream().map(name -> ":" + name).collect(Collectors.joining(", "));
        return jdbc.queryForObject("INSERT INTO master." + resource.table + " (" + columns + ") VALUES ("
                + bindings + ") RETURNING *", args, (row, number) -> read(resource, row));
    }

    Optional<MasterRecord> update(MasterResource resource, MasterKey key, MasterRecord before, String status,
            Map<String, Object> values) {
        var args = scopeArgs(key);
        args.put("id", before.id());
        args.put("version", before.version());
        args.put("status", status);
        for (var field : resource.fields) args.put(field.column(), values.get(field.key()));
        String assignments = resource.fields.stream().map(field -> field.column() + " = :" + field.column())
                .collect(Collectors.joining(", "));
        return jdbc.query("UPDATE master." + resource.table + " SET " + assignments
                        + ", status = :status, version = version + 1, updated_at = statement_timestamp()"
                        + " WHERE " + scopeWhere(key) + " AND id = :id AND version = :version RETURNING *",
                args, (row, number) -> read(resource, row)).stream().findFirst();
    }

    private static LinkedHashMap<String, Object> scopeArgs(MasterKey key) {
        var args = new LinkedHashMap<String, Object>();
        args.put("tenant_id", key.tenantId());
        if (key.itemId() != null) args.put("item_id", key.itemId());
        if (key.warehouseId() != null) args.put("warehouse_id", key.warehouseId());
        return args;
    }

    private static String scopeWhere(MasterKey key) {
        return scopeArgs(key).keySet().stream().map(column -> column + " = :" + column)
                .collect(Collectors.joining(" AND "));
    }

    private static MasterRecord read(MasterResource resource, ResultSet row) throws SQLException {
        var values = new LinkedHashMap<String, Object>();
        for (var field : resource.fields) values.put(field.key(), row.getObject(field.column()));
        return new MasterRecord(row.getLong("id"), row.getLong("tenant_id"),
                resource.scope == MasterResource.Scope.TENANT ? null : row.getLong("item_id"),
                resource.scope == MasterResource.Scope.WAREHOUSE ? row.getLong("warehouse_id") : null,
                row.getLong("version"), row.getString("status"),
                row.getObject("created_at", OffsetDateTime.class).toInstant(),
                row.getObject("updated_at", OffsetDateTime.class).toInstant(), values);
    }
}
