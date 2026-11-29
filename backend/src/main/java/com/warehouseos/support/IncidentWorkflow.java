package com.warehouseos.support;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.warehouseos.copilot.SupportDiagnostics;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class IncidentWorkflow {
    private final OpsDatabase db;
    private final InvestigationStore state;
    private final IncidentFacts facts;
    private final IncidentAnalysis analysis;
    private final SupportDiagnostics diagnostics;
    private final SupportKnowledge runbooks;

    IncidentWorkflow(OpsDatabase db, InvestigationStore state, IncidentFacts facts, IncidentAnalysis analysis,
                     SupportDiagnostics diagnostics, SupportKnowledge runbooks) {
        this.db = db;
        this.state = state;
        this.facts = facts;
        this.analysis = analysis;
        this.diagnostics = diagnostics;
        this.runbooks = runbooks;
    }

    Map<String,Object> advance(Scope scope, long incident, long id, int sequence, boolean useModel) {
        var claim = state.claim(scope, incident, id, sequence);
        if (claim != null) {
            long started = System.nanoTime();
            var result = perform(scope, claim, useModel);
            state.finish(scope, claim, result, (int) TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
        }
        return state.detail(scope, incident, id);
    }

    private InvestigationResult perform(Scope scope, InvestigationStore.Claim claim, boolean useModel) {
        try {
            db.scope(scope.tenantId(), scope.warehouseId(), claim.permission());
            var affectedId = claim.incident().get("affected_id") instanceof Number id ? id.longValue() : null;
            var category = (String) claim.incident().get("category");
            return switch (claim.kind()) {
                case "TEMPLATE" -> template(scope, claim, affectedId);
                case "REGISTERED_READ" -> InvestigationResult.collected(facts.read(scope, SupportSource.Entity.valueOf(claim.code()), affectedId));
                case "KNOWLEDGE" -> knowledge(scope, category);
                case "ASSESS" -> {
                    var evidence = analysis.convert(state.observations(scope, claim.runId()));
                    if (useModel && !diagnostics.allowsModel(scope)) {
                        yield new InvestigationResult("DENIED", "MODEL_POLICY_DISABLED", List.of(), IncidentAnalysis.deterministic(evidence), null);
                    }
                    yield analysis.assess(category, evidence, useModel);
                }
                case "REPORT" -> {
                    var visible = analysis.convert(state.observations(scope, claim.runId()));
                    var baseline = claim.run().get("baseline_id") instanceof Number id
                            ? analysis.convert(state.observations(scope, id.longValue())) : List.<IncidentAnalysis.Evidence>of();
                    yield new InvestigationResult("SUCCEEDED", "REPORT_READY", List.of(), List.of(),
                            IncidentAnalysis.report(category, visible, baseline, claim.verifying()));
                }
                default -> InvestigationResult.failed("FAILED", "UNREGISTERED_STEP");
            };
        } catch (AccessDeniedException denied) {
            return unavailable(claim, "DENIED", "EVIDENCE_FORBIDDEN");
        } catch (ResponseStatusException failure) {
            String reason = failure.getReason();
            return unavailable(claim, "FAILED", reason != null && reason.matches("[A-Z][A-Z0-9_]{0,62}") ? reason : "DIAGNOSTIC_READ_FAILED");
        } catch (DataAccessException failure) {
            return unavailable(claim, "FAILED", "SOURCE_UNAVAILABLE");
        }
    }

    private InvestigationResult template(Scope scope, InvestigationStore.Claim claim, Long reference) {
        String affectedKind = (String) claim.incident().get("affected_kind");
        if (affectedKind != null) db.scope(scope.tenantId(), scope.warehouseId(), SupportSource.Entity.valueOf(affectedKind).permission);
        var result = diagnostics.template(scope, claim.code(), affectedKind, reference,
                claim.verifying() ? null : claim.incident().get("window_start"), claim.verifying() ? null : claim.incident().get("window_end"));
        String source = "TEMPLATE_" + claim.code();
        var observations = new ArrayList<IncidentFacts.Fact>();
        for (var row : result.facts()) {
            var observed = IncidentFacts.observed(source, claim.permission(), "OBSERVED", row);
            row.put("projection", result.relation());
            row.put("exactTarget", result.exactTarget());
            row.put("sampleLimited", result.truncated());
            observations.add(new IncidentFacts.Fact(source, observed.reference(), claim.permission(), "OBSERVED", "OBSERVED", observed.occurred(),
                    observed.sourceCorrelation(), result.validationId(), result.historyId(), null, row));
        }
        if (observations.isEmpty()) observations.add(new IncidentFacts.Fact(source, null, claim.permission(), "NO_MATCH", "OBSERVED", null, null,
                result.validationId(), result.historyId(), null, v("projection", result.relation(), "exactTarget", result.exactTarget())));
        return InvestigationResult.collected(observations);
    }

    private InvestigationResult knowledge(Scope scope, String category) {
        var references = new ArrayList<>(diagnostics.knowledge(scope, category).stream().map(citation -> new IncidentFacts.Fact("KNOWLEDGE_CITATION",
                Long.toString(citation.chunkId()), "ai.knowledge.read", "OBSERVED", "OBSERVED", null, null, null, null,
                citation.documentId(), v("title", IncidentStore.sanitized(citation.title(), 160), "revision", citation.revision(), "section", citation.ordinal()))).toList());
        runbooks.list(scope,category,"","").stream().limit(3).forEach(article -> references.add(new IncidentFacts.Fact("SUPPORT_ARTICLE",
                (String) article.get("code"), IncidentStore.READ, "OBSERVED", "OBSERVED", IncidentFacts.time(article.get("published_at")),
                (java.util.UUID) article.get("correlation_id"), null, null, null,
                v("code",article.get("code"),"revision",article.get("revision"),"kind",article.get("kind")))));
        return InvestigationResult.collected(references.isEmpty()
                ? List.of(IncidentFacts.Fact.missing("KNOWLEDGE_SEARCH", "ai.knowledge.read", "NO_MATCH")) : references);
    }

    private static InvestigationResult unavailable(InvestigationStore.Claim claim, String state, String code) {
        return new InvestigationResult(state, code, List.of(IncidentFacts.Fact.missing("UNAVAILABLE_" + claim.code(), claim.permission(), "UNAVAILABLE")),
                List.of(), null);
    }
}
