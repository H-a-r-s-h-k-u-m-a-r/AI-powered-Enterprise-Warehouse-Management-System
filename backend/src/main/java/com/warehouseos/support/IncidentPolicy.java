package com.warehouseos.support;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class IncidentPolicy {
    private IncidentPolicy() {}

    record Check(String kind, String code, String permission) {}

    private static final Map<String,Check> PRIMARY = Map.ofEntries(
            Map.entry("INBOUND", template("MISSING_ASN", "inbound.read")),
            Map.entry("RECEIVING", template("INCOMPLETE_RECEIVING", "inbound.read")),
            Map.entry("PUTAWAY", template("PUTAWAY_BACKLOG", "inbound.read")),
            Map.entry("INVENTORY", template("INVENTORY_DISCREPANCY", "inventory.reconcile")),
            Map.entry("OUTBOUND", template("ORDER_ELIGIBILITY", "outbound.read")),
            Map.entry("WAVE", template("WAVE_SHORTAGE", "wave.read")),
            Map.entry("ALLOCATION", template("WAVE_SHORTAGE", "wave.read")),
            Map.entry("REPLENISHMENT", template("REPLENISHMENT_DEPENDENCY", "execution.read")),
            Map.entry("PICKING", template("MISSING_PICK_TASK", "execution.read")),
            Map.entry("PACKING", template("CARTON_CLOSURE", "execution.read")),
            Map.entry("SHIPPING", template("UNDELIVERED_SHIPMENT", "shipping.read")),
            Map.entry("LOADING", template("INCOMPLETE_LOAD_VERIFICATION", "shipping.diagnostics")),
            Map.entry("YARD", template("INCOMPLETE_LOAD_VERIFICATION", "shipping.diagnostics")),
            Map.entry("SCHEDULER", template("JOB_NOT_STARTED", "console.read")),
            Map.entry("INTEGRATOR", template("FAILED_MESSAGE", "integration.read")),
            Map.entry("DATABASE", template("INDEX_VALIDITY", "console.health.read")),
            Map.entry("APPLICATION", template("STALE_HOST", "console.health.read")),
            Map.entry("AUTOMATION", template("AUTOMATION_EXCEPTIONS", "automation.diagnose")));

    static final Map<String,String> EXPLANATIONS = Map.ofEntries(
            Map.entry("CAUSE_UNKNOWN", "The evidence does not establish a root cause. Confirm the affected record and compare the linked lifecycle history."),
            Map.entry("PROCESS_BLOCKED", "A process may be blocked. Check its current prerequisites and linked work records."),
            Map.entry("OUTCOME_MISMATCH", "Observed outcomes may disagree. Reconcile their source references and timestamps."),
            Map.entry("LINK_UNCONFIRMED", "A causal link is unconfirmed. Look for an explicit relationship in the source records."),
            Map.entry("PICK_BLOCKED_BY_REPLENISHMENT", "An explicit task dependency links blocked pick work to unfinished replenishment."),
            Map.entry("CLOSURE_VERIFICATION_FAILED", "The current load verification failed and its blocking codes are recorded."),
            Map.entry("DELIVERY_RECORDED_FAILURE", "A confirmed shipment has a matching failed delivery record for its outbox event."),
            Map.entry("MESSAGE_REJECTED_VALIDATION", "The message is failed and its latest attempt records a validation rejection."),
            Map.entry("EVIDENCE_CONFLICT", "Verified sources contain conflicting states. Review their explicit links and effective times."));

    static List<Check> build(String category, SupportSource.Entity entity) {
        var result = new ArrayList<Check>();
        result.add(PRIMARY.get(category));
        if (entity != null) result.add(new Check("REGISTERED_READ", entity.name(), entity.permission));
        if ("WAVE".equals(category) && entity == SupportSource.Entity.WAVE) {
            result.add(template("REPLENISHMENT_DEPENDENCY", "execution.read"));
        }
        result.add(new Check("KNOWLEDGE", "PUBLISHED_TROUBLESHOOTING", "ai.knowledge.read"));
        result.add(new Check("ASSESS", "ROOT_CAUSE", IncidentStore.EVIDENCE));
        result.add(new Check("REPORT", "IMPACT_AND_RESOLUTION", IncidentStore.EVIDENCE));
        return List.copyOf(result);
    }

    private static Check template(String code, String permission) {
        return new Check("TEMPLATE", code, permission);
    }

    static Map<String,Object> definition(String category) {
        var result = new LinkedHashMap<String,Object>();
        result.put("mode", "REVIEW_ONLY");
        result.put("procedure", switch (category) {
            case "INBOUND", "RECEIVING", "PUTAWAY" -> "Review the linked ASN, receipt and outstanding warehouse work in Inbound.";
            case "INVENTORY" -> "Compare the variance against the ledger and use the existing Inventory review and approval workflow.";
            case "WAVE", "ALLOCATION", "REPLENISHMENT", "PICKING" -> "Review the wave plan and any reserved replenishment or pick dependencies in Execution.";
            case "SHIPPING", "PACKING", "LOADING", "YARD" -> "Inspect carton verification, load evidence and any subscribed delivery attempts in the existing workspaces.";
            case "SCHEDULER", "APPLICATION" -> "Inspect job attempts, worker heartbeat and the active job configuration in Console.";
            case "INTEGRATOR" -> "Inspect the recorded validation code and the approved interface revision in Integrator.";
            case "AUTOMATION" -> "Compare the simulator command, acknowledgement, event and connection timeline. Escalate ambiguous outcomes for operator review.";
            default -> "Review the referenced records and escalate to the scoped domain owner when the evidence remains incomplete.";
        });
        result.put("preconditions", List.of("Confirm the affected source record and current warehouse scope", "Check for an active operator or concurrent business change"));
        result.put("risks", List.of("Repeating a business operation can duplicate effects", "Historical evidence can differ from current state"));
        result.put("verification", List.of("Record the manual action and supporting reference", "Rerun the linked diagnostic checks", "Compare before and after evidence under the same scope"));
        result.put("escalateWhen", "Escalate when the findings conflict, permissions are missing, or the source condition persists.");
        result.put("expectedOutcome", "The original symptom is absent and the linked record proves the intended operational state.");
        result.put("requiredPermissions", switch (category) {
            case "INVENTORY" -> List.of("inventory.read");
            case "SCHEDULER", "APPLICATION" -> List.of("console.read");
            case "INTEGRATOR" -> List.of("integration.read");
            case "AUTOMATION" -> List.of("automation.diagnose");
            case "SHIPPING", "PACKING", "LOADING", "YARD" -> List.of("shipping.read");
            case "WAVE", "ALLOCATION", "REPLENISHMENT", "PICKING" -> List.of("wave.read", "execution.read");
            case "INBOUND", "RECEIVING", "PUTAWAY" -> List.of("inbound.read");
            default -> List.of("support.review");
        });
        return result;
    }
}
