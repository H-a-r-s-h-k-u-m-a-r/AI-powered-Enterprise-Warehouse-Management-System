package com.warehouseos.copilot;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import static com.warehouseos.inbound.OpsDatabase.v;

/** The only diagnostic SQL entry point for background incident steps. It accepts registry codes, never SQL. */
@Component
@Profile("local")
public class SupportDiagnostics {
    private record Target(String projection, String column) {}
    private static final Map<String, Target> TARGETS = Map.ofEntries(
            Map.entry("MISSING_ASN:ASN", new Target("inbound_findings", "id")),
            Map.entry("ORDER_ELIGIBILITY:ORDER", new Target("outbound_findings", "order_id")),
            Map.entry("WAVE_SHORTAGE:WAVE", new Target("wave_findings", "wave_id")),
            Map.entry("MISSING_PICK_TASK:WAVE", new Target("execution_findings", "wave_id")),
            Map.entry("REPLENISHMENT_DEPENDENCY:WAVE", new Target("replenishment_dependency", "wave_id")),
            Map.entry("CARTON_CLOSURE:WAVE", new Target("execution_findings", "wave_id")),
            Map.entry("INCOMPLETE_LOAD_VERIFICATION:LOAD", new Target("shipping_findings", "load_id")),
            Map.entry("SHIPMENT_CONFIRMATION:SHIPMENT", new Target("shipping_findings", "shipment_id")),
            Map.entry("UNDELIVERED_SHIPMENT:DELIVERY", new Target("operational_findings", "reference_id")),
            Map.entry("JOB_NOT_STARTED:JOB_EXECUTION", new Target("job_executions", "id")),
            Map.entry("FAILED_JOB:JOB_EXECUTION", new Target("job_executions", "id")),
            Map.entry("FAILED_MESSAGE:INTEGRATION_MESSAGE", new Target("integration_messages", "id")),
            Map.entry("AUTOMATION_EXCEPTIONS:AUTOMATION_FINDING", new Target("automation_findings", "id")));

    public record Read(String relation, boolean exactTarget, List<Map<String,Object>> facts,
                       UUID validationId, long historyId, boolean truncated) {}
    public record ModelFinding(String code, String conclusion, List<Integer> evidence) {}
    public record ModelAssessment(String model, List<ModelFinding> findings) {}
    public record Citation(long documentId, long chunkId, String title, String revision, String ordinal) {}

    private final WorkbenchCatalog catalog;
    private final WorkbenchController workbench;
    private final OpsDatabase db;
    private final CopilotStore copilot;
    private final CopilotTransport transport;
    private final KnowledgeCenter knowledge;

    SupportDiagnostics(WorkbenchCatalog catalog, WorkbenchController workbench, OpsDatabase db,
                       CopilotStore copilot, CopilotTransport transport, KnowledgeCenter knowledge) {
        this.catalog = catalog;
        this.workbench = workbench;
        this.db = db;
        this.copilot = copilot;
        this.transport = transport;
        this.knowledge = knowledge;
    }

    public Read template(Scope scope, String code, String entity, Long reference, Object from, Object through) {
        long tenant = scope.tenantId(), warehouse = scope.warehouseId();
        db.scope(tenant, warehouse, WorkbenchCatalog.READ);
        db.scope(tenant, warehouse, WorkbenchCatalog.EXECUTE);
        var snapshot = catalog.list(scope);
        var template = catalog.templates(scope, snapshot).stream().filter(row -> row.code().equals(code)).findFirst()
                .orElseThrow(() -> new AccessDeniedException("The diagnostic template is outside the operator's current grants."));
        var parameters = new java.util.LinkedHashMap<>(template.parameters());
        var sql = new StringBuilder(template.sql().substring(0, template.sql().lastIndexOf(" LIMIT ")));
        var allowed = snapshot.require(template.relation()).columns().stream().map(WorkbenchCatalog.Column::name).toList();
        if ("INCOMPLETE_LOAD_VERIFICATION".equals(code)) append(sql, parameters, "code", "=", "finding", "TRAILER_CLOSURE_FAILURE");
        var target = reference == null ? null : TARGETS.get(code + ":" + entity);
        if (target != null) {
            if (!target.projection().equals(template.relation()) || !allowed.contains(target.column())) {
                throw new IllegalStateException("The support target must belong to the approved diagnostic relation.");
            }
            append(sql, parameters, target.column(), "=", "reference", reference.toString());
        }
        String timestamp = allowed.contains("observed_at") ? "observed_at" : allowed.contains("created_at") ? "created_at" : null;
        if (timestamp != null && from != null && through != null) {
            append(sql, parameters, timestamp, ">=", "window_start", time(from));
            append(sql, parameters, timestamp, "<=", "window_end", time(through));
        }
        var query = new WorkbenchController.Query(sql.append(" LIMIT 9").toString(), parameters);
        var validation = workbench.validate(tenant, warehouse, query);
        var approval = (UUID) validation.get("id");
        var result = workbench.execute(tenant, warehouse, new WorkbenchController.Run(approval, UUID.randomUUID(), query, false));
        var columns = (List<?>) result.get("columns");
        var rows = (List<?>) result.get("rows");
        var facts = new ArrayList<Map<String,Object>>();
        for (var item : rows.subList(0, Math.min(8, rows.size()))) {
            var cellValues = (List<?>) item;
            var row = v();
            for (int index = 0; index < columns.size(); index++) row.put((String) columns.get(index), cellValues.get(index));
            facts.add(row);
        }
        return new Read(template.relation(), target != null && (from == null || timestamp != null), facts, approval,
                Long.parseLong((String) result.get("historyId")), rows.size() > 8 || Boolean.TRUE.equals(result.get("truncated")));
    }

    private static void append(StringBuilder sql, Map<String,String> parameters, String column, String operator, String name, String value) {
        sql.append(parameters.isEmpty() ? " WHERE " : " AND ").append(column).append(' ').append(operator).append(" :").append(name);
        parameters.put(name, value);
    }

    private static String time(Object value) {
        return value instanceof java.sql.Timestamp timestamp ? timestamp.toInstant().toString() : value.toString();
    }

    public boolean allowsModel(Scope scope) {
        return copilot.allowsExternal(scope);
    }

    public boolean canReadTemplate(Scope scope, String code) {
        var relation = db.optional("SELECT relation_name FROM workbench.diagnostic_template WHERE code=:code", scope, v("code", code));
        return relation != null && catalog.visible(scope, (String) relation.get("relation_name"));
    }

    public List<Citation> knowledge(Scope scope, String category) {
        return knowledge.retrieve(scope, category).stream().limit(3).map(hit -> {
            var row = db.one("""
                    SELECT v.document_id FROM knowledge.chunk c JOIN knowledge.document_version v
                        ON (c.tenant_id,c.warehouse_id,c.version_id)=(v.tenant_id,v.warehouse_id,v.id)
                    WHERE c.tenant_id=:tenant_id AND c.warehouse_id=:warehouse_id AND c.id=:id
                    """, scope, v("id", hit.id()), "Knowledge document");
            return new Citation(OpsDatabase.number(row, "document_id"), hit.id(), hit.title(), hit.revision(), hit.ordinal());
        }).toList();
    }

    public boolean canReadKnowledge(Scope scope, long chunk) {
        return db.can(scope, KnowledgeCenter.READ) && knowledge.canReadChunk(scope, chunk);
    }

    public ModelAssessment interpret(String category, List<Map<String,Object>> evidence) {
        final JsonNode response;
        try { response = transport.assessIncident(v("category", category, "evidence", evidence)); }
        catch (CopilotTransport.Failure failure) { throw new ModelFailure(failure.code); }
        String model = response.path("model").asString("");
        if (!model.matches("gemini-[a-z0-9][a-z0-9.-]{0,72}")) throw new ModelFailure("PROVIDER_INVALID_OUTPUT");
        var output = response.path("draft").path("findings");
        if (!output.isArray() || output.size() > 3) throw new ModelFailure("PROVIDER_INVALID_OUTPUT");
        var findings = new ArrayList<ModelFinding>();
        for (var item : output) {
            var evidenceIds = item.path("evidence");
            if (!evidenceIds.isArray() || evidenceIds.size() > 6 || evidenceIds.valueStream().anyMatch(id -> !id.isIntegralNumber())) {
                throw new ModelFailure("PROVIDER_INVALID_OUTPUT");
            }
            findings.add(new ModelFinding(item.path("code").asString(""), item.path("conclusion").asString(""),
                    evidenceIds.valueStream().map(JsonNode::asInt).toList()));
        }
        return new ModelAssessment(model, findings);
    }

    public static final class ModelFailure extends RuntimeException {
        public ModelFailure(String code) { super(code); }
    }
}
