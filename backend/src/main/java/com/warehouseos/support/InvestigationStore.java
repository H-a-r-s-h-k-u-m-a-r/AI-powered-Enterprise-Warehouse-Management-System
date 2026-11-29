package com.warehouseos.support;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.warehouseos.copilot.SupportDiagnostics;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class InvestigationStore {
    private static final String RUN = "support.investigation";
    private static final String SCOPED = " WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id ";
    private static final List<String> ACTIVE = List.of("READY", "RUNNING");
    private static final int BUDGET_MS = 60_000;

    record Claim(Map<String,Object> incident, Map<String,Object> run, Map<String,Object> step, UUID token) {
        long runId() { return number(run, "id"); }
        long incidentId() { return number(incident, "id"); }
        int sequence() { return ((Number) step.get("sequence")).intValue(); }
        String code() { return (String) step.get("code"); }
        String kind() { return (String) step.get("kind"); }
        String permission() { return (String) step.get("permission"); }
        boolean verifying() { return "VERIFY".equals(run.get("purpose")); }
    }

    private final IncidentStore incidents;
    private final OpsDatabase db;
    private final SupportDiagnostics diagnostics;
    private final ObjectMapper mapper;

    InvestigationStore(IncidentStore incidents, OpsDatabase db, SupportDiagnostics diagnostics, ObjectMapper mapper) {
        this.incidents = incidents;
        this.db = db;
        this.diagnostics = diagnostics;
        this.mapper = mapper;
    }

    @Transactional
    public Map<String,Object> start(Scope scope, long incidentId, String expected, boolean verify) {
        authorize(scope, verify);
        var incident = incidents.lock(scope, incidentId);
        match(expected, number(incident, "version"));
        String status = (String) incident.get("status");
        if (verify ? !"WAITING_VERIFICATION".equals(status) : !List.of("OPEN", "INVESTIGATING", "ESCALATED").contains(status)) {
            throw conflict("This incident is outside the requested investigation or verification state.");
        }
        if (incidents.hasActiveInvestigation(scope, incidentId)) throw conflict("Finish or cancel the active investigation first.");
        var args = v("incident", incidentId);
        var baseline = verify ? db.one("SELECT id FROM " + RUN + SCOPED + """
                AND incident_id=:incident AND purpose='INVESTIGATE' AND status IN ('COMPLETE','PARTIAL')
                ORDER BY revision DESC LIMIT 1
                """, scope, args, "Completed baseline investigation") : null;
        long revision = db.count("SELECT COALESCE(max(revision),0)+1 FROM " + RUN + SCOPED + " AND incident_id=:incident", scope, args);
        var run = db.insert(RUN, scope, v("incident_id", incidentId, "revision", revision, "purpose", verify ? "VERIFY" : "INVESTIGATE",
                "budget_ms", BUDGET_MS, "baseline_id", baseline == null ? null : baseline.get("id"), "requested_by", db.actor(),
                "correlation_id", db.correlation()));
        String category = (String) incident.get("category");
        var entity = incident.get("affected_kind") instanceof String kind ? SupportSource.Entity.valueOf(kind) : null;
        var selected = IncidentPolicy.build(category, entity).stream()
                .filter(check -> !verify || !List.of("KNOWLEDGE", "ASSESS").contains(check.kind())).toList();
        for (int index = 0; index < selected.size(); index++) {
            var step = selected.get(index);
            db.execute("""
                    INSERT INTO support.investigation_step(tenant_id,warehouse_id,investigation_id,sequence,kind,code,permission)
                    VALUES (:tenant_id,:warehouse_id,:run,:sequence,:kind,:code,:permission)
                    """, scope, v("run", number(run, "id"), "sequence", index + 1, "kind", step.kind(), "code", step.code(), "permission", step.permission()));
        }
        var detail = v("investigationId", run.get("id").toString(), "revision", revision, "steps", selected.size());
        if (!verify && "OPEN".equals(status)) incidents.status(scope, incident, "INVESTIGATING", "INVESTIGATION_PLANNED", detail);
        else incidents.log(scope, incidentId, verify ? "VERIFICATION_PLANNED" : "INVESTIGATION_PLANNED", detail);
        return summary(run);
    }

    List<Map<String,Object>> history(Scope scope, long incident) {
        incidents.detail(scope, incident);
        return db.rows("SELECT * FROM " + RUN + SCOPED + " AND incident_id=:incident ORDER BY revision DESC LIMIT 30",
                scope, v("incident", incident)).stream().map(InvestigationStore::summary).toList();
    }

    Map<String,Object> detail(Scope scope, long incident, long id) {
        var run = forIncident(scope, incident, id, false);
        var view = summary(run);
        view.put("steps", db.rows("""
                SELECT sequence,kind,code,permission,status,duration_ms,outcome_code,completed_at
                FROM support.investigation_step
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND investigation_id=:id ORDER BY sequence
                """, scope, v("id", id)).stream().map(OpsDatabase::present).toList());
        return view;
    }

    List<Map<String,Object>> observations(Scope scope, long id) {
        var incident = db.one("""
                SELECT i.affected_kind FROM support.investigation r JOIN support.incident i
                ON (i.tenant_id,i.warehouse_id,i.id)=(r.tenant_id,r.warehouse_id,r.incident_id)
                WHERE r.tenant_id=:tenant_id AND r.warehouse_id=:warehouse_id AND r.id=:id
                """, scope, v("id", id), "Investigation");
        boolean targetVisible = !(incident.get("affected_kind") instanceof String kind)
                || db.can(scope, SupportSource.Entity.valueOf(kind).permission);
        return db.rows("""
                SELECT id,step,source,source_reference,source_permission,observation,time_kind,occurred_at,observed_at,correlation_id,
                       source_correlation_id,validation_id,query_history_id,document_id,facts::text AS facts
                FROM support.evidence WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND investigation_id=:id
                  AND observed_at>=statement_timestamp()-interval '90 days'
                ORDER BY COALESCE(occurred_at,observed_at),id LIMIT 66
                """, scope, v("id", id)).stream().filter(row -> permitted(scope, row, targetVisible)).toList();
    }

    Map<String,Object> evidence(Scope scope, long incident, long id) {
        forIncident(scope, incident, id, false);
        var visible = observations(scope, id);
        var evidence = visible.stream().map(row -> {
            var rendered = present(row);
            rendered.put("facts", facts(row));
            return rendered;
        }).toList();
        var args = v("id", id);
        var observedCount = db.count("SELECT count(*) FROM support.evidence" + SCOPED + " AND investigation_id=:id AND observation='OBSERVED'", scope, args);
        boolean allVisible = visible.stream().filter(row -> "OBSERVED".equals(row.get("observation"))).count() == observedCount;
        var report = allVisible ? db.optional("SELECT impact::text,resolution::text,verification FROM support.investigation_report"
                + SCOPED + " AND investigation_id=:id", scope, args) : null;
        if (report != null) {
            report.put("impact", mapper.readTree((String) report.get("impact")));
            if (db.can(scope, IncidentStore.REVIEW)) report.put("resolution", mapper.readTree((String) report.get("resolution")));
            else report.remove("resolution");
        }
        var assessments = assessments(scope, id, visible);
        return v("evidence", evidence, "assessments", assessments, "report", report, "partialVisibility", !allVisible);
    }

    @Transactional
    public Claim claim(Scope scope, long incidentId, long runId, int sequence) {
        var incident = incidents.lock(scope, incidentId);
        var run = forIncident(scope, incidentId, runId, true);
        authorize(scope, "VERIFY".equals(run.get("purpose")));
        if (!ACTIVE.contains(run.get("status"))) throw conflict("This investigation is finished.");
        if (sequence != number(run, "active_step")) throw conflict("Reload the plan before advancing the next step.");
        boolean reclaiming = "RUNNING".equals(run.get("status"));
        if (reclaiming && IncidentFacts.time(run.get("lease_expires_at")).isAfter(OffsetDateTime.now())) {
            throw conflict("This investigation step already has an active worker.");
        }
        if (reclaiming) {
            db.execute("UPDATE support.investigation_step SET duration_ms=COALESCE(duration_ms,0)+25000" + SCOPED
                    + " AND investigation_id=:id AND sequence=:sequence", scope, v("id", runId, "sequence", sequence));
        }
        long used = db.count("SELECT COALESCE(sum(duration_ms),0) FROM support.investigation_step" + SCOPED + " AND investigation_id=:id",
                scope, v("id", runId));
        // Reserve a whole bounded step before starting it, including its provider deadline.
        if (used > number(run, "budget_ms") - 14_000) {
            end(scope, runId, "PARTIAL");
            incidents.log(scope, incidentId, "INVESTIGATION_BUDGET", v("investigationId", Long.toString(runId), "durationMs", used));
            return null;
        }
        var step = db.one("SELECT * FROM support.investigation_step" + SCOPED + " AND investigation_id=:id AND sequence=:sequence",
                scope, v("id", runId, "sequence", sequence), "Pending investigation step");
        var token = UUID.randomUUID();
        db.execute("UPDATE " + RUN + " SET status='RUNNING',claim=:token,lease_expires_at=clock_timestamp()+interval '25 seconds'"
                + SCOPED + " AND id=:id", scope, v("id", runId, "token", token));
        return new Claim(incident, run, step, token);
    }

    @Transactional
    public void finish(Scope scope, Claim claim, InvestigationResult result, int milliseconds) {
        var incident = incidents.lock(scope, claim.incidentId());
        var current = forIncident(scope, claim.incidentId(), claim.runId(), true);
        if (!claim.token().equals(current.get("claim"))) return;
        for (var fact : result.facts()) appendEvidence(scope, claim, fact);
        for (var finding : result.findings()) appendFinding(scope, claim.runId(), finding);
        if (result.report() != null) appendReport(scope, claim.runId(), result.report());
        db.execute("""
                UPDATE support.investigation_step SET status=:status,outcome_code=:code,duration_ms=COALESCE(duration_ms,0)+:duration,completed_at=clock_timestamp()
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND investigation_id=:id AND sequence=:sequence
                """, scope, v("id", claim.runId(), "sequence", claim.sequence(), "status", result.status(), "code", result.code(), "duration", milliseconds));
        incidents.log(scope, claim.incidentId(), "INVESTIGATION_STEP", v("investigationId", Long.toString(claim.runId()),
                "sequence", claim.sequence(), "status", result.status(), "outcome", result.code(), "durationMs", milliseconds));
        var args = v("id", claim.runId());
        if (db.count("SELECT count(*) FROM support.investigation_step" + SCOPED + " AND investigation_id=:id AND status='PENDING'", scope, args) > 0) {
            db.execute("UPDATE " + RUN + " SET status='READY',active_step=active_step+1,claim=NULL,lease_expires_at=NULL"
                    + SCOPED + " AND id=:id", scope, args);
        } else {
            boolean partial = db.count("SELECT count(*) FROM support.investigation_step" + SCOPED
                    + " AND investigation_id=:id AND status IN ('FAILED','DENIED')", scope, args) > 0;
            end(scope, claim.runId(), partial ? "PARTIAL" : "COMPLETE");
            if (!partial && result.report() != null && "RESOLVED".equals(result.report().verification())
                    && "WAITING_VERIFICATION".equals(incident.get("status"))) {
                incidents.status(scope, incident, "RESOLVED", "VERIFICATION_RESOLVED", v("investigationId", Long.toString(claim.runId())));
            }
        }
    }

    @Transactional
    public Map<String,Object> cancel(Scope scope, long incident, long id) {
        incidents.lock(scope, incident);
        var run = forIncident(scope, incident, id, true);
        authorize(scope, "VERIFY".equals(run.get("purpose")));
        if (!ACTIVE.contains(run.get("status"))) throw conflict("This investigation is finished.");
        end(scope, id, "CANCELLED");
        incidents.log(scope, incident, "INVESTIGATION_CANCELLED", v("investigationId", Long.toString(id)));
        return detail(scope, incident, id);
    }

    private void end(Scope scope, long id, String status) {
        db.execute("UPDATE " + RUN + " SET status=:status,finished_at=clock_timestamp(),claim=NULL,lease_expires_at=NULL"
                + SCOPED + " AND id=:id", scope, v("id", id, "status", status));
    }

    private void authorize(Scope scope, boolean verify) {
        incidents.scope(scope.tenantId(), scope.warehouseId(), verify ? IncidentStore.VERIFY : IncidentStore.INVESTIGATE);
        incidents.scope(scope.tenantId(), scope.warehouseId(), IncidentStore.EVIDENCE);
    }

    private Map<String,Object> forIncident(Scope scope, long incident, long id, boolean lock) {
        return db.one("SELECT * FROM " + RUN + SCOPED + " AND incident_id=:incident AND id=:id" + (lock ? " FOR NO KEY UPDATE" : ""),
                scope, v("id", id, "incident", incident), "Investigation in this incident");
    }

    private static Map<String,Object> summary(Map<String,Object> run) {
        var result = present(run);
        result.remove("claim");
        result.remove("lease_expires_at");
        return result;
    }

    private boolean permitted(Scope scope, Map<String,Object> row, boolean targetVisible) {
        if (row.get("source_permission") instanceof String permission && !db.can(scope, permission)) return false;
        String source = (String) row.get("source");
        if (source.startsWith("TEMPLATE_")) {
            return targetVisible && db.can(scope, "ai.sql.read") && diagnostics.canReadTemplate(scope, source.substring("TEMPLATE_".length()));
        }
        return !"KNOWLEDGE_CITATION".equals(source) || diagnostics.canReadKnowledge(scope, Long.parseLong((String) row.get("source_reference")));
    }

    JsonNode facts(Map<String,Object> evidence) { return mapper.readTree((String) evidence.get("facts")); }

    long retain(Scope scope) {
        return db.count("SELECT support.redact_expired_evidence(:tenant_id,:warehouse_id)",scope,Map.of());
    }

    private void appendEvidence(Scope scope, Claim claim, IncidentFacts.Fact fact) {
        db.execute("""
                INSERT INTO support.evidence(tenant_id,warehouse_id,investigation_id,step,source,source_reference,source_permission,
                    observation,time_kind,occurred_at,correlation_id,source_correlation_id,validation_id,query_history_id,document_id,facts)
                VALUES (:tenant_id,:warehouse_id,:run,:step,:source,:reference,:permission,:observation,:time_kind,:occurred,
                    :correlation,:source_correlation,:validation,:history,:document,CAST(:facts AS jsonb))
                """, scope, v("run", claim.runId(), "step", claim.sequence(), "source", fact.source(), "reference", fact.reference(),
                "permission", fact.permission(), "observation", fact.observation(), "time_kind", fact.timeKind(), "occurred", fact.occurred(),
                "correlation", db.correlation(), "source_correlation", fact.sourceCorrelation(), "validation", fact.validation(),
                "history", fact.history(), "document", fact.document(), "facts", mapper.writeValueAsString(fact.values())));
    }

    private void appendFinding(Scope scope, long run, InvestigationResult.Finding finding) {
        var row = db.insert("support.assessment", scope, v("investigation_id", run, "finding_code", finding.code(),
                "conclusion", finding.conclusion(), "basis", finding.basis(), "provider", finding.provider(),
                "prompt_version", finding.provider() == null ? null : "warehouse-support-assessment-v3", "model_latency_ms", finding.latency()));
        for (var related : finding.links()) db.execute("""
                INSERT INTO support.assessment_evidence(tenant_id,warehouse_id,investigation_id,assessment_id,evidence_id,relationship)
                VALUES (:tenant_id,:warehouse_id,:run,:id,:evidence,:relationship)
                """, scope, v("run", run, "id", number(row, "id"), "evidence", related.evidenceId(), "relationship", related.relationship()));
    }

    private void appendReport(Scope scope, long run, InvestigationResult.Report report) {
        db.execute("""
                INSERT INTO support.investigation_report(tenant_id,warehouse_id,investigation_id,impact,resolution,verification)
                VALUES (:tenant_id,:warehouse_id,:id,CAST(:impact AS jsonb),CAST(:resolution AS jsonb),:verification)
                """, scope, v("id", run, "impact", mapper.writeValueAsString(report.impact()),
                "resolution", mapper.writeValueAsString(report.resolution()), "verification", report.verification()));
    }

    private List<Map<String,Object>> assessments(Scope scope, long id, List<Map<String,Object>> visible) {
        var allowed = visible.stream().map(row -> row.get("id")).collect(java.util.stream.Collectors.toSet());
        return db.rows("SELECT * FROM support.assessment" + SCOPED + " AND investigation_id=:id ORDER BY id LIMIT 12", scope, v("id", id))
                .stream().map(row -> {
                    var links = db.rows("SELECT evidence_id,relationship FROM support.assessment_evidence" + SCOPED
                            + " AND investigation_id=:id AND assessment_id=:assessment ORDER BY evidence_id", scope,
                            v("id", id, "assessment", row.get("id")));
                    if (links.stream().anyMatch(link -> !allowed.contains(link.get("evidence_id")))) return null;
                    var view = present(row);
                    view.put("links", links.stream().map(OpsDatabase::present).toList());
                    view.put("description", IncidentPolicy.EXPLANATIONS.get(row.get("finding_code")));
                    return view;
                }).filter(java.util.Objects::nonNull).toList();
    }
}
