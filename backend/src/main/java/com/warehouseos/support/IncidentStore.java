package com.warehouseos.support;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.warehouseos.copilot.CopilotRedaction;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class IncidentStore {
    static final String READ = "support.read";
    static final String CREATE = "support.create";
    static final String ASSIGN = "support.assign";
    static final String INVESTIGATE = "support.investigate";
    static final String EVIDENCE = "support.evidence";
    static final String REVIEW = "support.review";
    static final String VERIFY = "support.verify";
    static final String CLOSE = "support.close";
    private static final Pattern MAIL = Pattern.compile("(?i)\\b[\\w.%+-]+@[\\w.-]+\\.[a-z]{2,}\\b");
    private static final Pattern PHONE = Pattern.compile("(?<![\\w.])(?:\\+\\d{1,3}[ .-]?)?(?:\\(\\d{3}\\)|\\d{3})[ .-]\\d{3}[ .-]\\d{4}(?![\\w.])");
    private static final String FILTER = """
            FROM support.incident WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
            AND (:category='' OR category=:category) AND (:status='' OR status=:status)
            AND (:q='' OR strpos(lower(title),lower(:q))>0)
            """;

    enum Severity { LOW, MEDIUM, HIGH, CRITICAL }
    enum Action { ESCALATE, RECORD_MANUAL_RESOLUTION, REOPEN, CLOSE }
    record Draft(@NotBlank @Size(max=24) @jakarta.validation.constraints.Pattern(regexp="[A-Z_]+") String category,
                 @NotNull Severity severity, @NotBlank @Size(max=140) String title,
                 @NotBlank @Size(max=1500) String description, @NotNull SupportSource.Origin origin,
                 @Positive Long sourceId, @jakarta.validation.constraints.Pattern(regexp="[A-Z][A-Z0-9_]{0,63}") String sourceCode,
                 SupportSource.Entity affectedType, @Positive Long affectedId, OffsetDateTime from, OffsetDateTime through) {}
    record Triage(@NotNull Severity severity, @Positive Long assigneeId) {}
    record Change(@NotNull Action action, @NotBlank @Size(max=800) String note) {}
    record Comment(@NotBlank @Size(max=800) String body) {}

    private final OpsDatabase db;
    private final ObjectMapper mapper;

    IncidentStore(OpsDatabase db, ObjectMapper mapper) {
        this.db = db;
        this.mapper = mapper;
    }

    Scope scope(long tenant, long warehouse, String permission) {
        var scope = db.scope(tenant, warehouse, READ);
        if (!READ.equals(permission)) db.scope(tenant, warehouse, permission);
        return scope;
    }

    ResultPage<Map<String, Object>> list(Scope scope, CatalogPagination pagination, String category, String status, String query) {
        var page = pagination.toPageRequest();
        var args = v("category", category, "status", status, "q", query.strip(), "limit", page.getPageSize(), "offset", page.getOffset());
        var rows = db.rows("SELECT id,category,severity,title,status,assignee_id,version,created_at,updated_at " + FILTER
                + " ORDER BY id DESC LIMIT :limit OFFSET :offset", scope, args);
        return ResultPage.of(rows.stream().map(OpsDatabase::present).toList(), page,
                db.count("SELECT count(*) " + FILTER, scope, args));
    }

    Map<String, Object> detail(Scope scope, long id) {
        return disclose(scope, db.find("support.incident", scope, id));
    }

    List<Map<String, Object>> categories(Scope scope) {
        return db.rows("SELECT code,label FROM support.category ORDER BY label", scope, Map.of());
    }

    List<Map<String, Object>> timeline(Scope scope, long id, long after) {
        db.find("support.incident", scope, id);
        return db.rows("""
                SELECT id,actor_id,kind,correlation_id,recorded_at,detail::text AS detail
                FROM support.timeline WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND incident_id=:id
                  AND support.timeline.id>:after ORDER BY support.timeline.id LIMIT 50
                """, scope, v("id", id, "after", after)).stream().map(row -> {
                    var result = present(row);
                    result.put("detail", mapper.readTree((String) row.get("detail")));
                    return result;
                }).toList();
    }

    List<Map<String, Object>> assignees(Scope scope) {
        return db.rows("SELECT DISTINCT u.id,u.display_name " + eligibleAssignee()
                + " ORDER BY u.display_name,u.id LIMIT 50", scope, Map.of()).stream().map(OpsDatabase::present).toList();
    }

    @Transactional
    public Map<String, Object> create(Scope scope, Draft draft) {
        requireCategory(scope, draft.category());
        if ((draft.from() == null) != (draft.through() == null) || draft.from() != null &&
                (draft.through().isBefore(draft.from()) || draft.through().isAfter(draft.from().plusDays(31)))) {
            throw invalid("Supply an ordered investigation window of at most 31 days.");
        }
        var source = SupportSource.resolve(db, scope, draft.origin(), draft.sourceId(), draft.sourceCode(), draft.affectedType(), draft.affectedId());
        anchor(scope);
        var created = db.optional("""
                INSERT INTO support.incident(tenant_id,warehouse_id,category,severity,title,description,source_kind,
                    source_reference,source_permission,affected_kind,affected_id,window_start,window_end,created_by,correlation_id)
                VALUES (:tenant_id,:warehouse_id,:category,:severity,:title,:description,:origin,:source,:source_permission,
                    :affected_kind,:affected_id,:window_start,:window_end,:actor,:correlation)
                ON CONFLICT (tenant_id,warehouse_id,source_kind,source_reference) WHERE source_reference IS NOT NULL DO NOTHING
                RETURNING *
                """, scope, v("category", draft.category(), "severity", draft.severity().name(), "title", sanitized(draft.title(), 140),
                "description", sanitized(draft.description(), 1500), "origin", draft.origin().name(), "source", source.key(),
                "source_permission", source.permission(), "affected_kind", source.entity() == null ? null : source.entity().name(),
                "affected_id", source.entityId(), "window_start", draft.from(), "window_end", draft.through(),
                "actor", db.actor(), "correlation", db.correlation()));
        if (created == null) {
            var duplicate = db.one("""
                    SELECT * FROM support.incident WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND source_kind=:origin AND source_reference=:source
                    """, scope, v("origin", draft.origin().name(), "source", source.key()), "Source incident");
            var result = disclose(scope, duplicate);
            result.put("duplicate", true);
            return result;
        }
        log(scope, number(created, "id"), "CREATED", v("category", draft.category(), "severity", draft.severity(), "origin", draft.origin()));
        db.audit("SUPPORT_INCIDENT_CREATE", "support.incident", scope, null, summary(created));
        return disclose(scope, created);
    }

    @Transactional
    public Map<String, Object> triage(Scope scope, long id, String expected, Triage input) {
        var old = lock(scope, id);
        match(expected, number(old, "version"));
        if ("CLOSED".equals(old.get("status"))) throw conflict("Reopen the incident before reassigning it.");
        if (input.assigneeId() != null && db.count("SELECT count(DISTINCT u.id) " + eligibleAssignee()
                + " AND u.id=:assignee", scope, v("assignee", input.assigneeId())) != 1) {
            throw invalid("Select an enabled support engineer for this warehouse.");
        }
        var next = revise(scope, old, v("severity", input.severity().name(), "assignee_id", input.assigneeId()));
        log(scope, id, "TRIAGED", v("severity", input.severity(), "assigneeId", next.get("assignee_id")));
        db.audit("SUPPORT_INCIDENT_TRIAGE", "support.incident", scope, summary(old), summary(next));
        return disclose(scope, next);
    }

    @Transactional
    public Map<String, Object> change(Scope scope, long id, String expected, Change command) {
        var old = lock(scope, id);
        match(expected, number(old, "version"));
        var current = (String) old.get("status");
        String next = switch (command.action()) {
            case ESCALATE -> (List.of("OPEN", "INVESTIGATING", "WAITING_VERIFICATION").contains(current)) ? "ESCALATED" : null;
            case RECORD_MANUAL_RESOLUTION -> (List.of("INVESTIGATING", "ESCALATED").contains(current)) ? "WAITING_VERIFICATION" : null;
            case CLOSE -> "RESOLVED".equals(current) ? "CLOSED" : null;
            case REOPEN -> (List.of("RESOLVED", "CLOSED").contains(current)) ? "OPEN" : null;
        };
        if (next == null) throw conflict("This incident cannot make the requested transition.");
        if (command.action() != Action.ESCALATE && hasActiveInvestigation(scope, id)) {
            throw conflict("Finish or cancel the active investigation first.");
        }
        return disclose(scope, status(scope, old, next, command.action().name(), v("note", sanitized(command.note(), 800))));
    }

    @Transactional
    public void comment(Scope scope, long id, Comment input) {
        db.find("support.incident", scope, id);
        log(scope, id, "COMMENT", v("body", sanitized(input.body(), 800)));
    }

    boolean hasActiveInvestigation(Scope scope, long id) {
        return db.count("""
                SELECT count(*) FROM support.investigation WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                AND incident_id=:id AND status IN ('READY','RUNNING')
                """, scope, v("id", id)) != 0;
    }

    Map<String, Object> lock(Scope scope, long id) {
        return db.one("""
                SELECT * FROM support.incident WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id FOR NO KEY UPDATE
                """, scope, v("id", id), "Support incident");
    }

    Map<String, Object> status(Scope scope, Map<String, Object> old, String next, String action, Map<String, Object> detail) {
        var updated = revise(scope, old, v("status", next));
        detail.put("from", old.get("status"));
        detail.put("to", next);
        log(scope, number(old, "id"), action, detail);
        db.audit("SUPPORT_INCIDENT_STATUS", "support.incident", scope, summary(old), summary(updated));
        return updated;
    }

    void requireCategory(Scope scope, String category) {
        if (db.count("SELECT count(*) FROM support.category WHERE code=:code", scope, v("code", category)) != 1) {
            throw invalid("Select a registered incident category.");
        }
    }

    void anchor(Scope scope) {
        db.execute("""
                INSERT INTO workbench.warehouse_scope(tenant_id,warehouse_id,company_id)
                VALUES (:tenant_id,:warehouse_id,:company_id) ON CONFLICT (tenant_id,warehouse_id) DO NOTHING
                """, scope, v("company_id", scope.companyId()));
    }

    void log(Scope scope, long incident, String kind, Map<String, ?> detail) {
        db.execute("""
                INSERT INTO support.timeline(tenant_id,warehouse_id,incident_id,actor_id,kind,correlation_id,detail)
                VALUES (:tenant_id,:warehouse_id,:incident,:actor,:kind,:correlation,CAST(:detail AS jsonb))
                """, scope, v("incident", incident, "actor", db.actor(), "kind", kind, "correlation", db.correlation(),
                "detail", mapper.writeValueAsString(detail)));
    }

    private Map<String, Object> revise(Scope scope, Map<String, Object> old, Map<String, Object> changes) {
        changes.put("updated_at", OffsetDateTime.now());
        return db.revise("support.incident", scope, old, changes);
    }

    private Map<String, Object> disclose(Scope scope, Map<String, Object> row) {
        var result = present(row);
        if (row.get("source_permission") instanceof String permission && !db.can(scope, permission)) result.remove("source_reference");
        result.remove("source_permission");
        if (row.get("affected_kind") instanceof String kind && !db.can(scope, SupportSource.Entity.valueOf(kind).permission)) {
            result.remove("affected_kind");
            result.remove("affected_id");
        }
        return result;
    }

    private static Map<String, Object> summary(Map<String, Object> row) {
        return v("id", row.get("id"), "category", row.get("category"), "severity", row.get("severity"),
                "status", row.get("status"), "assignee_id", row.get("assignee_id"), "version", row.get("version"));
    }

    private static String eligibleAssignee() {
        return """
                FROM iam.user_profile u JOIN iam.user_role r ON r.user_id=u.id
                JOIN iam.role_permission rp ON rp.role_id=r.role_id JOIN iam.permission_master p ON p.id=rp.permission_id
                WHERE u.enabled AND u.kind='PERSON' AND p.code='support.investigate'
                  AND (r.scope='GLOBAL' OR (r.tenant_id=:tenant_id AND (r.scope='TENANT' OR r.warehouse_id=:warehouse_id)))
                """;
    }

    static String sanitized(String input, int limit) {
        var safe = PHONE.matcher(MAIL.matcher(CopilotRedaction.text(input, limit)).replaceAll("[redacted]")).replaceAll("[redacted]");
        if (safe.isBlank()) throw invalid("Enter text for this field.");
        return safe.substring(0, Math.min(limit, safe.length()));
    }
}
