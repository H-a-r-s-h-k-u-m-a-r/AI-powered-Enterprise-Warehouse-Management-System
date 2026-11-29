package com.warehouseos.support;

import java.util.List;
import java.util.Map;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class SupportKnowledge {
    enum Kind {
        KNOWN_ERROR("support.known_error.publish"), RUNBOOK("support.runbook.publish");
        final String permission;
        Kind(String permission) { this.permission = permission; }
    }
    enum Rating { HELPFUL, UNHELPFUL, INCORRECT }
    record Publication(@NotNull Kind kind, @NotBlank @Size(max=24) String category, @NotBlank @Size(max=160) String title,
                        @NotBlank @Size(max=800) String symptoms, @NotBlank @Size(max=800) String prerequisites,
                        @NotBlank @Size(max=1500) String diagnostics, @NotBlank @Size(max=800) String expectedEvidence,
                        @NotBlank @Size(max=1500) String resolution, @NotBlank @Size(max=800) String risks,
                        @NotBlank @Size(max=800) String verification,
                        @NotNull @Size(max=8) List<@Pattern(regexp="[a-z][a-z0-9_.]{2,79}") String> permissions) {}
    record Feedback(@NotNull Rating rating, @NotBlank @Size(max=800) String note) {}

    private final IncidentStore incidents;
    private final OpsDatabase db;
    private final ObjectMapper mapper;

    SupportKnowledge(IncidentStore incidents, OpsDatabase db, ObjectMapper mapper) {
        this.incidents = incidents;
        this.db = db;
        this.mapper = mapper;
    }

    List<Map<String,Object>> list(Scope scope, String category, String kind, String query) {
        return db.rows("""
                SELECT id,code,category,kind,revision,status,document::text AS content,published_at,correlation_id FROM (
                  SELECT DISTINCT ON (code) * FROM support.article
                  WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id ORDER BY code,revision DESC
                ) current
                WHERE status='PUBLISHED' AND (:category='' OR category=:category) AND (:kind='' OR kind=:kind)
                  AND (:query='' OR to_tsvector('english',(document->>'title')||' '||(document->>'symptoms')) @@ websearch_to_tsquery('english',:query))
                ORDER BY code LIMIT 40
                """, scope, v("category", category, "kind", kind, "query", query)).stream().map(this::render).toList();
    }

    List<Map<String,Object>> summaries(Scope scope, String kind, String query) {
        return list(scope,"",kind,query).stream().limit(5).map(row -> v("id",row.get("id"),"code",row.get("code"),
                "title",((tools.jackson.databind.JsonNode) row.get("content")).path("title").asString(""),
                "revision",row.get("revision"),"category",row.get("category"))).toList();
    }

    @Transactional
    public Map<String,Object> publish(Scope scope, String code, String expected, Publication article) {
        incidents.scope(scope.tenantId(), scope.warehouseId(), article.kind().permission);
        incidents.requireCategory(scope, article.category());
        for (var permission : article.permissions()) {
            if (db.count("SELECT count(*) FROM iam.permission_master WHERE code=:code", scope, v("code", permission)) != 1) {
                throw invalid("Select only registered procedure permissions.");
            }
        }
        var current = latest(scope, code);
        long revision = current == null ? 0 : number(current, "revision");
        match(expected, revision);
        if (current != null && !article.kind().name().equals(current.get("kind"))) throw conflict("An article code keeps its original type.");
        incidents.anchor(scope);
        return append(scope, code, article.kind().name(), article.category(), revision + 1, "PUBLISHED", v(
                "title", IncidentStore.sanitized(article.title(), 160), "symptoms", IncidentStore.sanitized(article.symptoms(),800),
                "prerequisites", IncidentStore.sanitized(article.prerequisites(),800), "diagnostics", IncidentStore.sanitized(article.diagnostics(),1500),
                "expectedEvidence", IncidentStore.sanitized(article.expectedEvidence(),800), "resolution", IncidentStore.sanitized(article.resolution(),1500),
                "risks", IncidentStore.sanitized(article.risks(),800), "verification", IncidentStore.sanitized(article.verification(),800),
                "permissions", List.copyOf(article.permissions())));
    }

    @Transactional
    public Map<String,Object> retire(Scope scope, String code, String expected) {
        var current = latest(scope, code);
        if (current == null) throw new com.warehouseos.foundation.CatalogNotFound("Support article");
        var kind = Kind.valueOf((String) current.get("kind"));
        incidents.scope(scope.tenantId(),scope.warehouseId(),kind.permission);
        long revision = number(current,"revision");
        match(expected, revision);
        if ("RETIRED".equals(current.get("status"))) throw conflict("This article is already retired.");
        return append(scope, code, kind.name(), (String) current.get("category"), revision + 1, "RETIRED", Map.of());
    }

    @Transactional
    public void rate(Scope scope, Long incident, Long run, String code, Integer revision, Feedback feedback) {
        db.insert("support.feedback", scope, v("incident_id", incident, "investigation_id", run, "article_code", code,
                "article_revision", revision, "rating", feedback.rating().name(), "note", IncidentStore.sanitized(feedback.note(),800),
                "actor_id", db.actor(), "correlation_id", db.correlation()));
        if (incident != null) incidents.log(scope, incident, "ENGINEER_FEEDBACK", v("investigationId", run.toString(), "rating", feedback.rating()));
    }

    private Map<String,Object> latest(Scope scope, String code) {
        return db.optional("""
                SELECT id,kind,category,revision,status FROM support.article WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                AND code=:code ORDER BY revision DESC LIMIT 1
                """, scope, v("code", code));
    }

    private Map<String,Object> append(Scope scope, String code, String kind, String category, long revision, String status,
                                      Map<String,Object> document) {
        var inserted = db.one("""
                INSERT INTO support.article(tenant_id,warehouse_id,code,kind,category,revision,status,document,published_by,correlation_id)
                VALUES (:tenant_id,:warehouse_id,:code,:kind,:category,:revision,:status,CAST(:content AS jsonb),:actor,:correlation)
                RETURNING id,code,category,kind,revision,status,document::text AS content,published_at,correlation_id
                """, scope, v("code", code, "kind", kind, "category", category, "revision", revision, "status", status,
                "content", mapper.writeValueAsString(document), "actor", db.actor(), "correlation", db.correlation()), "Published article");
        db.audit("SUPPORT_ARTICLE_REVISION", "support.article", scope, null, v("id", inserted.get("id"), "code", code,
                "revision", revision, "status", status));
        return render(inserted);
    }

    private Map<String,Object> render(Map<String,Object> row) {
        var result = present(row);
        result.put("content", mapper.readTree((String) row.get("content")));
        return result;
    }
}
