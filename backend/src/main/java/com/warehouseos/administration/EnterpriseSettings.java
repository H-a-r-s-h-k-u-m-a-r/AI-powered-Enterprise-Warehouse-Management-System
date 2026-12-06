package com.warehouseos.administration;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import com.warehouseos.audit.AuditLog;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.iam.Scope;
import com.warehouseos.iam.ScopeDirectory;
import com.warehouseos.iam.SessionAccess;
import com.warehouseos.inbound.OpsDatabase;

import static com.warehouseos.inbound.OpsDatabase.invalid;
import static com.warehouseos.inbound.OpsDatabase.v;

@Service
@Profile("local")
public class EnterpriseSettings {
    static final String READ = "administration.config.read";
    static final String MANAGE = "administration.config.manage";

    public enum Setting {
        OPERATIONS_LOG_RETENTION_DAYS(90), OPERATIONS_RETENTION_PREVIEW(true);

        private final Object defaultValue;

        Setting(Object defaultValue) { this.defaultValue = defaultValue; }

        private Object validate(JsonNode value) {
            if (defaultValue instanceof Boolean) {
                if (!value.isBoolean()) throw invalid("The feature flag requires a boolean value.");
                return value.booleanValue();
            }
            if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 30 || value.asInt() > 3650) {
                throw invalid("Retention days must be an integer from 30 to 3650.");
            }
            return value.asInt();
        }
    }

    public enum Process { OPERATIONS }

    public record Context(@Positive Long tenantId, @Positive Long companyId, @Positive Long warehouseId,
                          @Positive Long zoneId, Process process) {
        Scope scope() { return new Scope(tenantId, companyId, warehouseId); }

        String level() {
            if (zoneId != null) return process == null ? "ZONE" : "ZONE_PROCESS";
            if (warehouseId != null) return process == null ? "WAREHOUSE" : "WAREHOUSE_PROCESS";
            if (companyId != null) return "COMPANY";
            return tenantId == null ? "SYSTEM" : "TENANT";
        }

        static Context operations(Scope scope) {
            return new Context(scope.tenantId(), scope.companyId(), scope.warehouseId(), null, Process.OPERATIONS);
        }
    }

    record Revision(long targetId, long revision, boolean inherit, Object value, long actorId,
                    UUID correlationId, OffsetDateTime createdAt) {}
    record Effective(Object value, String source, Context sourceContext, Revision revision) {}
    record Inspection(Setting code, String type, Object defaultValue, long localVersion, Revision local, Effective effective) {}
    record Change(Boolean inherit, JsonNode value) {}
    record Summary(Setting code, Object value, String source, Long revision,
                   @com.fasterxml.jackson.annotation.JsonProperty("correlation_id") UUID correlationId) {}

    private static final String EXACT = """
            t.code=:code AND t.tenant_id IS NOT DISTINCT FROM :tenant AND t.company_id IS NOT DISTINCT FROM :company
            AND t.warehouse_id IS NOT DISTINCT FROM :warehouse AND t.zone_id IS NOT DISTINCT FROM :zone
            AND t.process IS NOT DISTINCT FROM :process
            """;
    private static final String CURRENT = """
            FROM config.setting_target t JOIN LATERAL (
                SELECT * FROM config.setting_revision WHERE target_id=t.id ORDER BY revision DESC LIMIT 1
            ) r ON true
            """;
    private static final RowMapper<Revision> REVISIONS = (row, index) -> new Revision(row.getLong("target_id"),
            row.getLong("revision"), row.getBoolean("inherit"), row.getObject("integer_value") != null
                    ? row.getObject("integer_value", Integer.class) : row.getObject("boolean_value", Boolean.class),
            row.getLong("actor_id"), row.getObject("correlation_id", UUID.class),
            row.getObject("created_at", OffsetDateTime.class));

    private final NamedParameterJdbcTemplate jdbc;
    private final ScopeDirectory scopes;
    private final SessionAccess access;
    private final AuditLog audit;
    private final OpsDatabase operations;

    EnterpriseSettings(NamedParameterJdbcTemplate jdbc, ScopeDirectory scopes, SessionAccess access,
                       AuditLog audit, OpsDatabase operations) {
        this.jdbc = jdbc;
        this.scopes = scopes;
        this.access = access;
        this.audit = audit;
        this.operations = operations;
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Inspection inspect(Setting setting, Context context) {
        authorize(context, READ);
        return inspection(setting, context, current(setting, context));
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public List<Summary> summaries(long tenant, long warehouse) {
        var context = Context.operations(operations.scope(tenant, warehouse, READ));
        return List.of(Setting.OPERATIONS_LOG_RETENTION_DAYS, Setting.OPERATIONS_RETENTION_PREVIEW).stream()
                .map(code -> {
                    var result = effective(code, context);
                    var revision = result.revision();
                    return new Summary(code, result.value(), result.source(), revision == null ? null : revision.revision(),
                            revision == null ? null : revision.correlationId());
                }).toList();
    }

    @Transactional(readOnly = true)
    public List<Revision> history(Setting setting, Context context, CatalogPagination pagination) {
        authorize(context, READ);
        var page = pagination.toPageRequest();
        var args = bindings(setting, context);
        args.put("size", page.getPageSize());
        args.put("offset", page.getOffset());
        return jdbc.query("SELECT r.* FROM config.setting_target t JOIN config.setting_revision r ON r.target_id=t.id WHERE "
                + EXACT + " ORDER BY r.revision DESC LIMIT :size OFFSET :offset", args, REVISIONS);
    }

    @Transactional
    public Inspection publish(Setting setting, Context context, String expected, Change change) {
        authorize(context, MANAGE);
        boolean inherit = Boolean.TRUE.equals(change.inherit());
        boolean validValue = change.value() != null && !change.value().isNull();
        if (inherit == validValue) throw invalid("Supply a typed value or request inheritance.");
        Object value = inherit ? null : setting.validate(change.value());
        var args = bindings(setting, context);
        // Serialize only publishers for this setting and context. The runtime role has append-only table privileges.
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(:key,0))",
                v("key", "warehouseos.enterprise-settings:" + setting.name() + ':' + context), (row, index) -> true);
        var before = current(setting, context);
        long next = version(before) + 1;
        OpsDatabase.match(expected, next - 1);
        jdbc.update("""
                INSERT INTO config.setting_target(code,tenant_id,company_id,warehouse_id,zone_id,process)
                VALUES (:code,:tenant,:company,:warehouse,:zone,:process) ON CONFLICT DO NOTHING
                """, args);
        args.putAll(v("next", next, "inherit", inherit, "integer_value", value instanceof Integer ? value : null,
                "boolean_value", value instanceof Boolean ? value : null, "actor", access.actor().id(),
                "correlation", operations.correlation()));
        var after = jdbc.query("""
                INSERT INTO config.setting_revision(target_id,code,revision,inherit,integer_value,boolean_value,actor_id,correlation_id)
                SELECT t.id,t.code,:next,:inherit,:integer_value,:boolean_value,:actor,:correlation
                FROM config.setting_target t WHERE
                """ + EXACT + " RETURNING *", args, REVISIONS).getFirst();
        audit.change("PUBLISH", "ENTERPRISE_SETTING", after.targetId(), context.scope(),
                before == null ? null : v("code", setting, "context", context, "revision", before),
                v("code", setting, "context", context, "revision", after));
        return inspection(setting, context, after);
    }

    public int operationalRetentionDays(Scope scope) {
        return (Integer) effective(Setting.OPERATIONS_LOG_RETENTION_DAYS, Context.operations(scope)).value();
    }

    public boolean retentionPreviewEnabled(Scope scope) {
        return (Boolean) effective(Setting.OPERATIONS_RETENTION_PREVIEW, Context.operations(scope)).value();
    }

    private Inspection inspection(Setting setting, Context context, Revision local) {
        return new Inspection(setting, setting.defaultValue instanceof Boolean ? "FLAG" : "INTEGER",
                setting.defaultValue, version(local), local, effective(setting, context));
    }

    private static long version(Revision revision) { return revision == null ? 0 : revision.revision(); }

    private Revision current(Setting setting, Context context) {
        return jdbc.query("SELECT r.* " + CURRENT + " WHERE " + EXACT, bindings(setting, context), REVISIONS)
                .stream().findFirst().orElse(null);
    }

    private Effective effective(Setting setting, Context context) {
        return jdbc.query("SELECT t.tenant_id,t.company_id,t.warehouse_id,t.zone_id,t.process,r.* " + CURRENT + """
                WHERE t.code=:code AND NOT r.inherit
                    AND (t.tenant_id IS NULL OR t.tenant_id=:tenant) AND (t.company_id IS NULL OR t.company_id=:company)
                    AND (t.warehouse_id IS NULL OR t.warehouse_id=:warehouse) AND (t.zone_id IS NULL OR t.zone_id=:zone)
                    AND (t.process IS NULL OR t.process=:process)
                ORDER BY (t.zone_id IS NOT NULL) DESC,(t.process IS NOT NULL) DESC,(t.warehouse_id IS NOT NULL) DESC,
                         (t.company_id IS NOT NULL) DESC,(t.tenant_id IS NOT NULL) DESC LIMIT 1
                """, bindings(setting, context), (row, index) -> {
                    var process = row.getString("process");
                    var source = new Context(row.getObject("tenant_id", Long.class), row.getObject("company_id", Long.class),
                            row.getObject("warehouse_id", Long.class), row.getObject("zone_id", Long.class),
                            process == null ? null : Process.valueOf(process));
                    var revision = REVISIONS.mapRow(row, index);
                    return new Effective(revision.value(), source.level(), source, revision);
                }).stream().findFirst().orElse(new Effective(setting.defaultValue, "DEFAULT", null, null));
    }

    private void authorize(Context context, String permission) {
        var scope = context.scope();
        if (scope.tenantId() == null && scope.companyId() != null
                || scope.companyId() == null && scope.warehouseId() != null
                || scope.warehouseId() == null && (context.zoneId() != null || context.process() != null)) {
            throw invalid("Supply the complete hierarchy for the requested scope.");
        }
        access.require(permission, scope);
        if (scope.warehouseId() != null && !scopes.warehouse(scope.warehouseId()).equals(scope)
                || scope.warehouseId() == null && scope.companyId() != null
                    && !Objects.equals(scopes.company(scope.companyId()).tenantId(), scope.tenantId())) {
            throw new CatalogNotFound("Configuration scope");
        }
        if (scope.tenantId() != null && jdbc.queryForObject("SELECT count(*) FROM tenant.tenant_master WHERE id=:id",
                v("id", scope.tenantId()), Long.class) != 1) throw new CatalogNotFound("Configuration tenant");
        if (context.zoneId() != null && jdbc.queryForObject("""
                SELECT count(*) FROM facility.warehouse_zone WHERE id=:zone AND warehouse_id=:warehouse
                """, v("zone", context.zoneId(), "warehouse", scope.warehouseId()), Long.class) != 1) {
            throw new CatalogNotFound("Configuration zone");
        }
    }

    private static Map<String, Object> bindings(Setting setting, Context context) {
        return v("code", setting.name(), "tenant", context.tenantId(), "company", context.companyId(),
                "warehouse", context.warehouseId(), "zone", context.zoneId(),
                "process", context.process() == null ? null : context.process().name());
    }
}
