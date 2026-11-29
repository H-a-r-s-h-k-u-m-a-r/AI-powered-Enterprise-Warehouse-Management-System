package com.warehouseos.support;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.warehouseos.copilot.SupportDiagnostics;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import static com.warehouseos.inbound.OpsDatabase.number;
import static com.warehouseos.inbound.OpsDatabase.v;

@Component
@Profile("local")
class IncidentAnalysis {
    private static final Set<String> MODEL_CODES = Set.of("PROCESS_BLOCKED", "OUTCOME_MISMATCH", "LINK_UNCONFIRMED", "CAUSE_UNKNOWN");
    private static final Set<String> MODEL_CONCLUSIONS = Set.of("PROBABLE", "POSSIBLE", "UNKNOWN", "REJECTED");
    private static final Set<String> FAILURE = Set.of("FAILED", "DEAD_LETTER", "RETRY_WAIT");
    private final InvestigationStore store;
    private final SupportDiagnostics diagnostics;

    record Evidence(long id, String source, String observation, JsonNode facts) {}

    IncidentAnalysis(InvestigationStore store, SupportDiagnostics diagnostics) {
        this.store = store;
        this.diagnostics = diagnostics;
    }

    List<Evidence> convert(List<Map<String,Object>> rows) {
        return rows.stream().map(row -> new Evidence(number(row,"id"), (String) row.get("source"),
                (String) row.get("observation"), store.facts(row))).toList();
    }

    InvestigationResult assess(String category, List<Evidence> evidence, boolean useModel) {
        var findings = new ArrayList<>(deterministic(evidence));
        if (!useModel) return new InvestigationResult("SUCCEEDED", "DETERMINISTIC_ASSESSMENT", List.of(), findings, null);
        var conflict = conflicting(evidence);
        var representative = new LinkedHashMap<String,Evidence>();
        for (var observation : evidence) {
            String label = conflict.contains(observation.id()) ? "CONFLICT" : signal(observation);
            representative.putIfAbsent(label, observation);
        }
        var supplied = List.copyOf(representative.values());
        var input = new ArrayList<Map<String,Object>>();
        var signals = List.copyOf(representative.keySet());
        for (int index = 0; index < supplied.size(); index++) {
            input.add(v("id", index + 1, "signal", signals.get(index)));
        }
        long started = System.nanoTime();
        try {
            var result = diagnostics.interpret(category, input);
            int elapsed = (int) java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started);
            findings.addAll(modelFindings(result, supplied, !conflict.isEmpty(), elapsed));
            return new InvestigationResult("SUCCEEDED", "MODEL_ASSESSMENT", List.of(), findings, null);
        } catch (SupportDiagnostics.ModelFailure failure) {
            return new InvestigationResult("FAILED", failure.getMessage(), List.of(), findings, null);
        }
    }

    static List<InvestigationResult.Finding> modelFindings(SupportDiagnostics.ModelAssessment response, List<Evidence> supplied,
                                                           boolean conflict, int elapsed) {
        var outputs = new ArrayList<InvestigationResult.Finding>();
        var codes = new HashSet<String>();
        if (response.findings().isEmpty() || response.findings().size() > 3) throw modelRejected();
        for (var item : response.findings()) {
            if (!MODEL_CODES.contains(item.code()) || !MODEL_CONCLUSIONS.contains(item.conclusion()) || !codes.add(item.code())
                    || Set.copyOf(item.evidence()).size() != item.evidence().size()
                    || item.evidence().stream().anyMatch(ref -> ref < 1 || ref > supplied.size())) throw modelRejected();
            boolean unknown = "UNKNOWN".equals(item.conclusion());
            var observed = item.evidence().stream().filter(ref -> material(supplied.get(ref-1))).count();
            if (unknown != "CAUSE_UNKNOWN".equals(item.code()) || !unknown && observed == 0
                    || "PROBABLE".equals(item.conclusion()) && (observed < 2 || conflict)) throw modelRejected();
            var links = item.evidence().stream().map(ref -> new InvestigationResult.Link(supplied.get(ref-1).id(),
                    unknown ? "CONTEXT" : "REJECTED".equals(item.conclusion()) ? "CONTRADICTS" : "SUPPORTS")).toList();
            outputs.add(new InvestigationResult.Finding(item.code(), item.conclusion(), "MODEL", response.model(), elapsed, links));
        }
        return outputs;
    }

    private static SupportDiagnostics.ModelFailure modelRejected() {
        return new SupportDiagnostics.ModelFailure("PROVIDER_INVALID_OUTPUT");
    }

    static List<InvestigationResult.Finding> deterministic(List<Evidence> evidence) {
        var outcomes = new ArrayList<InvestigationResult.Finding>();
        var conflict = conflicting(evidence);
        if (!conflict.isEmpty()) {
            outcomes.add(new InvestigationResult.Finding("EVIDENCE_CONFLICT", "UNKNOWN", "DETERMINISTIC", null, null,
                    conflict.stream().sorted().map(id -> new InvestigationResult.Link(id, "CONTRADICTS")).toList()));
        } else {
            evidence.stream().filter(IncidentAnalysis::observed).forEach(item -> {
                String cause = verifiedCause(item, evidence);
                if (cause != null && outcomes.stream().noneMatch(known -> known.code().equals(cause))) {
                    var links = new ArrayList<>(List.of(new InvestigationResult.Link(item.id(), "SUPPORTS")));
                    if ("DELIVERY_RECORDED_FAILURE".equals(cause)) first(evidence,"SHIPMENT_CONFIRMATION")
                            .ifPresent(related -> links.add(new InvestigationResult.Link(related.id(), "SUPPORTS")));
                    if ("MESSAGE_REJECTED_VALIDATION".equals(cause)) first(evidence,"INTEGRATION_MESSAGE")
                            .ifPresent(related -> links.add(new InvestigationResult.Link(related.id(), "SUPPORTS")));
                    outcomes.add(new InvestigationResult.Finding(cause, "CONFIRMED", "DETERMINISTIC", null, null, links));
                }
            });
        }
        if (outcomes.isEmpty()) outcomes.add(new InvestigationResult.Finding("CAUSE_UNKNOWN", "UNKNOWN", "DETERMINISTIC", null, null,
                evidence.stream().filter(IncidentAnalysis::observed).limit(3).map(item -> new InvestigationResult.Link(item.id(), "CONTEXT")).toList()));
        return outcomes;
    }

    private static String verifiedCause(Evidence row, List<Evidence> evidence) {
        var facts = row.facts();
        return switch (row.source()) {
            case "PICK_REPLENISHMENT_LINK" -> "PLANNED".equals(facts.path("request_status").asString())
                    && "BLOCKED".equals(facts.path("pick_status").asString())
                    && !"COMPLETED".equals(facts.path("prerequisite_status").asString()) ? "PICK_BLOCKED_BY_REPLENISHMENT" : null;
            case "CURRENT_LOAD_VERIFICATION" -> facts.path("passed").isBoolean() && !facts.path("passed").asBoolean()
                    && !facts.path("blocking_codes").asString("").isBlank() ? "CLOSURE_VERIFICATION_FAILED" : null;
            case "SHIPMENT_DELIVERY" -> FAILURE.contains(facts.path("status").asString(""))
                    && first(evidence, "SHIPMENT_CONFIRMATION").isPresent() ? "DELIVERY_RECORDED_FAILURE" : null;
            case "MESSAGE_ATTEMPT" -> "FAILED".equals(facts.path("status").asString())
                    && Set.of("DOMAIN_VALIDATION_REJECTED","INVALID_TRANSFORMATION").contains(facts.path("error_code").asString(""))
                    && first(evidence,"INTEGRATION_MESSAGE").filter(entity -> FAILURE.contains(entity.facts().path("status").asString(""))).isPresent()
                    && evidence.stream().filter(item -> "MESSAGE_ATTEMPT".equals(item.source()) && observed(item))
                        .mapToInt(item -> item.facts().path("attempt_number").asInt()).max().orElse(0)==facts.path("attempt_number").asInt()
                    ? "MESSAGE_REJECTED_VALIDATION" : null;
            default -> null;
        };
    }

    static Set<Long> conflicting(List<Evidence> rows) {
        var result = new HashSet<Long>();
        for (var link : rows.stream().filter(row -> observed(row) && "PICK_REPLENISHMENT_LINK".equals(row.source())).toList()) {
            if ("PLANNED".equals(link.facts().path("request_status").asString()) && "COMPLETED".equals(link.facts().path("prerequisite_status").asString())) {
                result.add(link.id());
            }
        }
        var current = first(rows, "INTEGRATION_MESSAGE");
        if (current.isPresent() && FAILURE.contains(current.get().facts().path("status").asString(""))) {
            rows.stream().filter(row -> observed(row) && "MESSAGE_ATTEMPT".equals(row.source()))
                    .max(java.util.Comparator.comparingInt(row -> row.facts().path("attempt_number").asInt()))
                    .filter(row -> "PROCESSED".equals(row.facts().path("status").asString())).ifPresent(row -> {
                        result.add(row.id()); result.add(current.get().id());
                    });
        }
        return result;
    }

    static InvestigationResult.Report report(String category, List<Evidence> observations, List<Evidence> baseline, boolean verify) {
        var impact = new LinkedHashMap<String,Object>();
        impact.put("scope", "CURRENT_WAREHOUSE");
        impact.put("observed", observations.stream().filter(IncidentAnalysis::observed).map(Evidence::id).map(String::valueOf).toList());
        impact.put("potential", "Unobserved downstream effects require a separate authorized check.");
        first(observations,"WAVE_DEMAND").ifPresent(row -> {
            impact.put("affectedOrdersInWave", row.facts().path("orders").asText());
            impact.put("affectedLinesInWave", row.facts().path("lines").asText());
        });
        first(observations,"WAVE_ALLOCATION").ifPresent(row -> impact.put("allocatedBaseUnits", row.facts().path("allocated_base_units").asText()));
        var blocked = observations.stream().filter(IncidentAnalysis::observed).filter(row -> "PICK_REPLENISHMENT_LINK".equals(row.source())
                && "BLOCKED".equals(row.facts().path("pick_status").asString())).toList();
        if (!blocked.isEmpty()) impact.put("observedBlockedPickTasks", blocked.stream().map(row -> row.facts().path("pick_task_id").asString()).distinct().count());
        if (first(observations,"SHIPMENT").isPresent()) impact.put("observedShipments", 1);
        first(observations,"INTEGRATION_MESSAGE").filter(row -> FAILURE.contains(row.facts().path("status").asString("")))
                .ifPresent(row -> impact.put("observedFailedTransactions", 1));
        first(observations,"JOB_HOST").filter(row -> "QUEUED".equals(row.facts().path("status").asString())
                && row.facts().path("scheduled_at").isString()).ifPresent(row -> impact.put("observedQueuedExecutions", 1));
        var verification = verify ? compare(baseline, observations) : null;
        if (verify) impact.put("baselineEvidence", baseline.stream().map(Evidence::id).map(String::valueOf).toList());
        return new InvestigationResult.Report(impact, IncidentPolicy.definition(category), verification);
    }

    static String compare(List<Evidence> baseline, List<Evidence> after) {
        if (baseline.stream().noneMatch(IncidentAnalysis::observed) || after.stream().noneMatch(IncidentAnalysis::observed)
                || !conflicting(baseline).isEmpty() || !conflicting(after).isEmpty()) return "INSUFFICIENT_EVIDENCE";
        var targeted = baseline.stream().filter(IncidentAnalysis::observed).filter(row -> row.source().startsWith("TEMPLATE_")
                && row.facts().path("exactTarget").asBoolean()).map(Evidence::source).collect(java.util.stream.Collectors.toSet());
        if (after.stream().anyMatch(row -> observed(row) && targeted.contains(row.source())
                && row.facts().path("exactTarget").asBoolean())) return "UNRESOLVED";
        var previouslyBlocked = baseline.stream().filter(IncidentAnalysis::observed)
                .filter(row -> "PICK_BLOCKED_BY_REPLENISHMENT".equals(verifiedCause(row, baseline))).toList();
        if (!previouslyBlocked.isEmpty()) {
            for (var blocked : previouslyBlocked) {
                var same = after.stream().filter(IncidentAnalysis::observed).filter(row -> "PICK_REPLENISHMENT_LINK".equals(row.source())
                        && row.facts().path("pick_task_id").equals(blocked.facts().path("pick_task_id"))).findFirst();
                if (same.isEmpty()) return "INSUFFICIENT_EVIDENCE";
                if (!"COMPLETED".equals(same.get().facts().path("request_status").asString())
                        || "BLOCKED".equals(same.get().facts().path("pick_status").asString())) return "UNRESOLVED";
            }
            return "RESOLVED";
        }
        if (targeted.contains("TEMPLATE_WAVE_SHORTAGE") && first(after,"WAVE")
                .filter(row -> List.of("PLANNED","RELEASED").contains(row.facts().path("status").asString("") )).isPresent()
                && after.stream().anyMatch(row -> "TEMPLATE_WAVE_SHORTAGE".equals(row.source()) && "NO_MATCH".equals(row.observation())
                    && row.facts().path("exactTarget").asBoolean())) return "RESOLVED";
        var states = Map.of("RECONCILIATION", List.of("RESOLVED","MATCHED"), "INTEGRATION_MESSAGE", List.of("PROCESSED"),
                "JOB_EXECUTION", List.of("SUCCEEDED"), "DELIVERY", List.of("ACKNOWLEDGED","DELIVERED"),
                "ASN", List.of("RECEIVED","CLOSED"), "TASK", List.of("COMPLETED"));
        for (var state : states.entrySet()) {
            var before = first(baseline,state.getKey());
            var later = first(after,state.getKey());
            if (before.isEmpty() || later.isEmpty() || !before.get().facts().path("id").equals(later.get().facts().path("id"))) continue;
            String old = before.get().facts().path("status").asString("");
            if (old.isBlank() || state.getValue().contains(old)) continue;
            return state.getValue().contains(later.get().facts().path("status").asString("")) ? "RESOLVED" : "UNRESOLVED";
        }
        var oldLoad = first(baseline,"CURRENT_LOAD_VERIFICATION");
        var newLoad = first(after,"CURRENT_LOAD_VERIFICATION");
        if (oldLoad.isPresent() && newLoad.isPresent() && !oldLoad.get().facts().path("passed").asBoolean()) {
            return newLoad.get().facts().path("passed").asBoolean() ? "RESOLVED" : "UNRESOLVED";
        }
        return "INSUFFICIENT_EVIDENCE";
    }

    private static java.util.Optional<Evidence> first(List<Evidence> evidence, String source) {
        return evidence.stream().filter(IncidentAnalysis::observed).filter(row -> source.equals(row.source())).findFirst();
    }

    private static boolean observed(Evidence evidence) { return "OBSERVED".equals(evidence.observation()); }

    private static boolean material(Evidence evidence) {
        return observed(evidence) && !List.of("KNOWLEDGE_CITATION", "SUPPORT_ARTICLE").contains(evidence.source());
    }

    private static String signal(Evidence evidence) {
        if (!observed(evidence)) return evidence.observation();
        if (!material(evidence)) return "REFERENCE_ONLY";
        if (evidence.source().startsWith("TEMPLATE_")) return "CURRENT_FINDING";
        if ("BLOCKED".equals(evidence.facts().path("pick_status").asString())
                || "CURRENT_LOAD_VERIFICATION".equals(evidence.source()) && evidence.facts().path("passed").isBoolean()
                    && !evidence.facts().path("passed").asBoolean()) return "WORK_BLOCKED";
        if (FAILURE.contains(evidence.facts().path("status").asString(""))) return "PROCESS_FAILED";
        return evidence.facts().has("status") ? "ENTITY_OBSERVED" : "RELATED_RECORD";
    }
}
