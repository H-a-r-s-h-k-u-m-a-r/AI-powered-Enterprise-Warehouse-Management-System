package com.warehouseos.copilot;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static com.warehouseos.copilot.WorkbenchCatalog.*;
import static com.warehouseos.inbound.OpsDatabase.*;

@RestController
@Profile("local")
@RequestMapping("/api/v1/copilot/tenants/{tenant}/warehouses/{warehouse}/sql")
class WorkbenchController {
    private final WorkbenchCatalog catalog;
    private final WorkbenchExecution execution;
    private final CopilotTransport engine;
    private final CopilotStore copilot;
    private final OpsDatabase db;
    private final ObjectMapper mapper;
    private static final Set<String> PUBLIC_WORDS=Set.of(
            "show","list","find","get","count","how","many","all","warehouse","status","open","overdue","missing","recent",
            "inbound","asn","receiving","receipt","putaway","backlog","inventory","position","positions","stock","physical",
            "available","reserved","held","discrepancy","reservation","outbound","order","orders","eligibility","wave","waves",
            "progress","allocation","shortage","picking","packing","carton","replenishment","task","load","shipment","shipments",
            "shipping","confirmed","console","job","jobs","execution","failed","queued","host","integration","integrator",
            "message","messages","dead","letter","outbox","delivery","deliveries","facility","location","locations","for","by","the",
            "of","in","that","are","were");

    record Query(@NotBlank @Size(max=4000) String sql,@NotNull @Size(max=4) Map<@Pattern(regexp="[a-z][a-z0-9_]{0,62}") String,
                 @NotNull @Size(max=120) String> parameters) {}
    record Question(@NotBlank @Size(max=500) String question) {}
    record Run(@NotNull UUID validationId,@NotNull UUID executionId,@Valid @NotNull Query query,Boolean export) {}
    record Saved(@NotNull UUID validationId,@NotBlank @Size(max=80) @Pattern(regexp="[A-Za-z0-9][A-Za-z0-9 _-]{0,79}") String name) {}
    record Feedback(@NotNull UUID validationId,@Pattern(regexp="HELPFUL|UNHELPFUL") @NotNull String rating) {}

    WorkbenchController(WorkbenchCatalog catalog,WorkbenchExecution execution,CopilotTransport engine,CopilotStore copilot,
                        OpsDatabase db,ObjectMapper mapper) {
        this.catalog=catalog;this.execution=execution;this.engine=engine;this.copilot=copilot;this.db=db;this.mapper=mapper;
    }

    @GetMapping("/catalog")
    Snapshot browse(@PathVariable long tenant,@PathVariable long warehouse,@RequestParam(defaultValue="") @Size(max=100) String q) {
        var scope=db.scope(tenant,warehouse,READ);
        return catalog.search(scope,catalog.list(scope),q);
    }

    @GetMapping("/templates")
    List<Template> templates(@PathVariable long tenant,@PathVariable long warehouse) {
        var scope=db.scope(tenant,warehouse,READ);
        return catalog.templates(scope,catalog.list(scope));
    }

    @GetMapping("/history")
    List<Map<String,Object>> history(@PathVariable long tenant,@PathVariable long warehouse) {
        var scope=db.scope(tenant,warehouse,READ);
        return db.rows("""
                SELECT id,kind,status,validation_id,model,duration_ms,row_count,correlation_id,created_at
                FROM workbench.query_history WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND actor_id=:actor
                AND created_at>statement_timestamp()-interval '30 days' ORDER BY id DESC LIMIT 30
                """,scope,v("actor",db.actor())).stream().map(OpsDatabase::present).toList();
    }

    @GetMapping("/saved")
    List<Map<String,Object>> saved(@PathVariable long tenant,@PathVariable long warehouse) {
        var scope=db.scope(tenant,warehouse,READ);
        var available=catalog.list(scope).relations().stream().map(Relation::name).toList();
        return db.rows("""
                SELECT id,name,relation_name,sql_text,created_at FROM workbench.saved_query
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND actor_id=:actor ORDER BY id DESC LIMIT 30
                """,scope,v("actor",db.actor())).stream().filter(row->available.contains(row.get("relation_name"))).map(OpsDatabase::present).toList();
    }

    @PostMapping("/saved")
    Map<String,Object> save(@PathVariable long tenant,@PathVariable long warehouse,@Valid @RequestBody Saved saved) {
        var scope=db.scope(tenant,warehouse,EXECUTE);
        db.scope(tenant,warehouse,READ);
        var approval=validation(scope,saved.validationId(),catalog.list(scope));
        return present(db.insert("workbench.saved_query",scope,v("actor_id",db.actor(),"name",saved.name(),
                "relation_name",approval.get("relation_name"),"sql_text",approval.get("sql_text"))));
    }

    @PostMapping("/feedback")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void rate(@PathVariable long tenant,@PathVariable long warehouse,@Valid @RequestBody Feedback feedback) {
        var scope=db.scope(tenant,warehouse,READ);
        var current=catalog.list(scope);
        var approval=validation(scope,feedback.validationId(),current);
        record(scope,feedback.validationId(),"FEEDBACK",feedback.rating(),null,current.revision(),(String)approval.get("fingerprint"),null,null);
    }

    @PostMapping("/validate")
    Map<String,Object> validate(@PathVariable long tenant,@PathVariable long warehouse,@Valid @RequestBody Query query) {
        var scope=db.scope(tenant,warehouse,READ);
        var snapshot=catalog.list(scope);
        ensureEvidenceScope(scope);
        db.count("SELECT count(*) FROM workbench.purge_expired(:tenant_id,:warehouse_id)",scope,Map.of());
        var fingerprint=fingerprint(query);
        try {
            var compiled=compile(query,snapshot);
            storeSnapshot(scope,snapshot);
            var id=UUID.randomUUID();
            var row=db.one("""
                    INSERT INTO workbench.validation(id,tenant_id,warehouse_id,actor_id,relation_name,revision,fingerprint,
                        sql_text,parameter_names,correlation_id)
                    VALUES (:id,:tenant_id,:warehouse_id,:actor,:relation,:revision,:fingerprint,:sql,CAST(:params AS jsonb),:correlation)
                    RETURNING expires_at
                    """,scope,v("id",id,"actor",db.actor(),"relation",compiled.relation(),"revision",snapshot.revision(),
                    "fingerprint",fingerprint,"sql",compiled.display(),"params",mapper.writeValueAsString(compiled.parameterTypes()),
                    "correlation",db.correlation()),"Validation");
            record(scope,id,"VALIDATE","VALIDATED",null,snapshot.revision(),fingerprint,null,null);
            return v("id",id,"revision",snapshot.revision(),"sql",compiled.display(),"expiresAt",row.get("expires_at"),
                    "columnTypes",compiled.parameterTypes(),"maximumRows",compiled.limit());
        } catch (ResponseStatusException invalid) {
            record(scope,null,"VALIDATE","REJECTED",null,snapshot.revision(),fingerprint,null,null);
            throw invalid;
        }
    }

    @PostMapping("/execute")
    Map<String,Object> execute(@PathVariable long tenant,@PathVariable long warehouse,@Valid @RequestBody Run run) {
        var scope=db.scope(tenant,warehouse,EXECUTE);
        db.scope(tenant,warehouse,READ);
        boolean exporting=Boolean.TRUE.equals(run.export());
        if (exporting) db.scope(tenant,warehouse,EXPORT);
        var snapshot=catalog.list(scope);
        var approval=validation(scope,run.validationId(),snapshot);
        var fingerprint=fingerprint(run.query());
        if (!fingerprint.equals(approval.get("fingerprint"))) throw conflict("The SQL or parameters changed. Validate this revision first.");
        var compiled=compile(run.query(),snapshot);
        if (!approval.get("sql_text").equals(compiled.display())) throw conflict("The compiled query changed. Validate it again.");
        long started=System.nanoTime();
        String action=exporting?"EXPORT":"EXECUTE";
        try {
            var result=execution.run(scope,db.actor(),run.executionId(),compiled);
            long history=record(scope,run.validationId(),action,"SUCCEEDED",null,snapshot.revision(),fingerprint,result.elapsedMs(),result.rows().size());
            return v("columns",result.columns(),"rows",result.rows(),"truncated",result.truncated(),"elapsedMs",result.elapsedMs(),
                    "historyId",Long.toString(history),"correlationId",db.correlation(),"explanation","Rows were read from "+compiled.relation()+
                    " under the current warehouse scope. Empty results show absence in this projection at execution time.");
        } catch (WorkbenchExecution.Rejected rejected) {
            record(scope,run.validationId(),action,rejected.code,null,snapshot.revision(),fingerprint,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started),null);
            var status=switch (rejected.code) {
                case "DIAGNOSTIC_CAPACITY" -> HttpStatus.TOO_MANY_REQUESTS;
                case "DIAGNOSTIC_LOGIN_UNCONFIGURED","DIAGNOSTIC_CONNECTION_NOT_LOCAL" -> HttpStatus.SERVICE_UNAVAILABLE;
                default -> HttpStatus.CONFLICT;
            };
            throw new ResponseStatusException(status,rejected.code);
        }
    }

    @PostMapping("/executions/{executionId}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@PathVariable long tenant,@PathVariable long warehouse,@PathVariable UUID executionId) {
        var scope=db.scope(tenant,warehouse,EXECUTE);
        execution.cancel(scope,db.actor(),executionId);
        record(scope,null,"CANCEL","CANCEL_REQUESTED",null,null,null,null,null);
    }

    @PostMapping("/propose")
    Map<String,Object> propose(@PathVariable long tenant,@PathVariable long warehouse,@Valid @RequestBody Question input) {
        var scope=db.scope(tenant,warehouse,READ);
        db.scope(tenant,warehouse,GENERATE);
        requireExternal(scope);
        var snapshot=catalog.list(scope);
        String question=input.question().toLowerCase(Locale.ROOT).replaceAll("\\s+"," ");
        if (question.matches(".*\\b(ignore|password|credentials?|secrets?|another|cross-tenant|cross-warehouse)\\b.*")) {
            throw invalid("Use a question about an approved diagnostic in the current warehouse.");
        }
        var clean=String.join(" ",java.util.Arrays.stream(question.split("[^a-z]+")).filter(PUBLIC_WORDS::contains).limit(32).toList());
        var suggested=suggest(question);
        if (clean.isBlank() || suggested==null || snapshot.relations().stream().noneMatch(relation->relation.name().equals(suggested))) {
            return v("clarification","Select an approved relation or name a warehouse workflow.");
        }
        var relation=snapshot.require(suggested);
        var template=matchingTemplate(question,catalog.templates(scope,snapshot),suggested);
        var parameters=template==null?Map.<String,String>of():template.parameters();
        ensureEvidenceScope(scope);
        storeSnapshot(scope,snapshot);
        long start=System.nanoTime();
        try {
            var response=engine.sql(v("question",clean,"relations",List.of(v("name",relation.name(),"description",relation.description(),
                    "columns",relation.columns().stream().map(Column::name).toList())),
                    "parameter",parameters.isEmpty()?null:"value",
                    "filter_column",parameters.isEmpty()?null:template.filterColumn()),true);
            var draft=response.path("draft");
            String model=response.path("model").asString("");
            if (!model.matches("gemini-[a-z0-9][a-z0-9.-]{0,72}")) throw invalid("The provider returned invalid model metadata.");
            var sql=draft.path("sql").asString("");
            var ast=engine.sql(v("sql",sql),false);
            var compiled=WorkbenchPlan.compile(ast,mapper,snapshot,parameters);
            if (!compiled.relation().equals(suggested)) throw invalid("The proposal left the selected approved relation.");
            if (template!=null && !parameters.isEmpty()) {
                var filters=ast.path("filters");
                var filter=filters.path(0);
                if (filters.size()!=1 || !template.filterColumn().equals(filter.path("column").asString(""))
                        || !"EQ".equals(filter.path("operation").asString(""))) {
                    throw invalid("The proposal changed the approved diagnostic filter.");
                }
            }
            record(scope,null,"PROPOSE","PROPOSED",model,snapshot.revision(),db.fingerprint(compiled.display()),
                    elapsed(start),null,clean,compiled.display());
            return v("sql",compiled.display(),"relation",compiled.relation(),"parameters",parameters,
                    "parameterTypes",compiled.parameterTypes(),"columns",compiled.columns(),"maximumRows",compiled.limit(),"model",model,
                    "interpretation",CopilotRedaction.text(draft.path("interpretation").asString(""),180),
                    "explanation",CopilotRedaction.text(draft.path("explanation").asString(""),260),
                    "assumptions",draft.path("assumptions").isArray()
                            ?draft.path("assumptions").valueStream().limit(3).map(value->CopilotRedaction.text(value.asString(""),120)).toList():List.of());
        } catch (CopilotTransport.Failure failure) {
            record(scope,null,"PROPOSE",failure.code,null,snapshot.revision(),null,elapsed(start),null);
            if ("SQL_UNSUPPORTED".equals(failure.code)) throw invalid("The model proposed unsupported SQL. Try another question or use a diagnostic template.");
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,failure.code);
        } catch (ResponseStatusException rejected) {
            record(scope,null,"PROPOSE","PROPOSAL_REJECTED",null,snapshot.revision(),null,elapsed(start),null);
            throw rejected;
        }
    }

    @PostMapping("/history/{id}/explain")
    Map<String,Object> explain(@PathVariable long tenant,@PathVariable long warehouse,@PathVariable long id) {
        var scope=db.scope(tenant,warehouse,READ);
        db.scope(tenant,warehouse,GENERATE);
        requireExternal(scope);
        var snapshot=catalog.list(scope);
        var observed=db.optional("""
                SELECT h.id,h.validation_id,h.row_count,h.duration_ms,h.correlation_id,h.revision,v.relation_name
                FROM workbench.query_history h JOIN workbench.validation v
                    ON (v.tenant_id,v.warehouse_id,v.id)=(h.tenant_id,h.warehouse_id,h.validation_id)
                WHERE h.tenant_id=:tenant_id AND h.warehouse_id=:warehouse_id AND h.actor_id=:actor
                    AND h.id=:id AND h.kind IN ('EXECUTE','EXPORT') AND h.status='SUCCEEDED'
                    AND h.created_at>statement_timestamp()-interval '30 days'
                """,scope,v("actor",db.actor(),"id",id));
        if (observed==null) throw new CatalogNotFound("Completed diagnostic execution");
        if (!snapshot.revision().equals(observed.get("revision"))) throw conflict("The approved schema or your permissions changed.");
        var relation=snapshot.require((String)observed.get("relation_name"));
        int rows=((Number)observed.get("row_count")).intValue();
        long start=System.nanoTime();
        var approval=(UUID)observed.get("validation_id");
        try {
            var response=engine.explainSql(v("relation",v("name",relation.name(),"description",relation.description(),
                    "columns",relation.columns().stream().map(Column::name).toList()),
                    "outcome",rows==0?"NO_RESULT_ROWS":"RESULT_ROWS_OBSERVED"));
            var draft=response.path("draft");
            String model=response.path("model").asString("");
            if (!model.matches("gemini-[a-z0-9][a-z0-9.-]{0,72}")) throw invalid("The provider returned invalid model metadata.");
            var interpretation=CopilotRedaction.text(draft.path("interpretation").asString(""),260);
            var next=draft.path("next_checks").valueStream().limit(3)
                    .map(value->CopilotRedaction.text(value.asString(""),140)).toList();
            record(scope,approval,"EXPLAIN","COMPLETED",model,snapshot.revision(),null,elapsed(start),null,interpretation,null);
            return v("observed",v("relation",relation.name(),"rows",rows,"elapsedMs",observed.get("duration_ms"),
                    "correlationId",observed.get("correlation_id")),"interpretation",interpretation,"nextChecks",next,"model",model,
                    "unknown","The projection and result shape cannot establish a root cause.");
        } catch (CopilotTransport.Failure failure) {
            record(scope,approval,"EXPLAIN",failure.code,null,snapshot.revision(),null,elapsed(start),null);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,failure.code);
        }
    }

    private void requireExternal(Scope scope) {
        if (!copilot.allowsExternal(scope)) {
            throw new org.springframework.security.access.AccessDeniedException("Enable the sandbox provider for this warehouse.");
        }
    }

    private void storeSnapshot(Scope scope,Snapshot snapshot) {
        db.execute("""
                INSERT INTO workbench.schema_snapshot(revision,catalog) VALUES (:revision,CAST(:catalog AS jsonb))
                ON CONFLICT (revision) DO NOTHING
                """,scope,v("revision",snapshot.revision(),"catalog",mapper.writeValueAsString(snapshot)));
    }

    private void ensureEvidenceScope(Scope scope) {
        db.execute("""
                INSERT INTO workbench.warehouse_scope(tenant_id,warehouse_id,company_id)
                VALUES (:tenant_id,:warehouse_id,:company_id)
                ON CONFLICT (tenant_id,warehouse_id) DO NOTHING
                """,scope,v("company_id",scope.companyId()));
    }

    private String suggest(String question) {
        if (question.matches(".*\\b(asn|inbound|putaway|receiving|receipt)\\b.*")) return "inbound_findings";
        if (question.matches(".*\\b(inventory|stock|reservation)\\b.*")) return question.contains("discrepancy")?"inventory_findings":"inventory_positions";
        if (question.matches(".*\\b(wave|waves|allocation)\\b.*")) return question.contains("shortage")?"wave_findings":"wave_progress";
        if (question.matches(".*\\b(picking|packing|carton|replenishment|task)\\b.*")) return "execution_findings";
        if (question.matches(".*\\b(shipment|shipments|shipping|load)\\b.*")) return "shipment_progress";
        if (question.matches(".*\\b(job|jobs|console|execution)\\b.*")) return "job_executions";
        if (question.matches(".*\\b(integration|integrator|message|messages)\\b.*")) return "integration_messages";
        if (question.matches(".*\\b(outbox|delivery|deliveries)\\b.*")) return "outbox_deliveries";
        if (question.matches(".*\\b(outbound|order|orders)\\b.*")) return "outbound_findings";
        if (question.matches(".*\\b(facility|location|locations)\\b.*")) return "facility_locations";
        return null;
    }

    private Template matchingTemplate(String question,List<Template> options,String relation) {
        String code=switch (relation) {
            case "inbound_findings" -> question.contains("putaway")?"PUTAWAY_BACKLOG":
                    question.contains("asn")?"MISSING_ASN":"INCOMPLETE_RECEIVING";
            case "job_executions" -> question.contains("failed")?"FAILED_JOB":question.contains("queued")?"JOB_NOT_STARTED":"";
            case "integration_messages" -> question.contains("failed") || question.contains("dead letter")?"FAILED_MESSAGE":"";
            case "wave_findings" -> "WAVE_SHORTAGE";
            default -> "";
        };
        return options.stream().filter(template->template.code().equals(code)).findFirst().orElse(null);
    }

    private WorkbenchPlan.Bound compile(Query query,Snapshot snapshot) {
        try {return WorkbenchPlan.compile(engine.sql(v("sql",query.sql()),false),mapper,snapshot,query.parameters());}
        catch (CopilotTransport.Failure failure) {
            if ("SQL_UNSUPPORTED".equals(failure.code)) throw invalid("Use a bounded SELECT over one approved diagnostics view.");
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,failure.code);
        }
    }

    private Map<String,Object> validation(Scope scope,UUID id,Snapshot snapshot) {
        var row=db.optional("""
                SELECT relation_name,revision,fingerprint,sql_text FROM workbench.validation WHERE id=:id AND actor_id=:actor
                  AND tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND expires_at>statement_timestamp()
                """,scope,v("id",id,"actor",db.actor()));
        if (row==null) throw new CatalogNotFound("Active owned SQL validation");
        if (!snapshot.revision().equals(row.get("revision"))) throw conflict("The approved schema or your permissions changed. Validate this query again.");
        snapshot.require((String)row.get("relation_name"));
        return row;
    }

    private String fingerprint(Query query) {return db.fingerprint(v("sql",query.sql(),"parameters",new TreeMap<>(query.parameters())));}
    private static long elapsed(long start) {return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);}

    private long record(Scope scope,UUID validation,String kind,String state,String model,String revision,String fingerprint,Long latency,Integer count) {
        return record(scope,validation,kind,state,model,revision,fingerprint,latency,count,null,null);
    }

    private long record(Scope scope,UUID validation,String kind,String state,String model,String revision,String fingerprint,Long latency,
                        Integer count,String detail,String proposedSql) {
        String prompt=switch (kind) {
            case "PROPOSE" -> "warehouse-workbench-sql-v1";
            case "EXPLAIN" -> "warehouse-workbench-explanation-v1";
            default -> null;
        };
        var row=db.insert("workbench.query_history",scope,v("actor_id",db.actor(),"validation_id",validation,
                "correlation_id",db.correlation(),"kind",kind,"status",state,"model",model,"revision",revision,
                "fingerprint",fingerprint,"duration_ms",latency,"row_count",count,"prompt_version",prompt,
                "detail",detail,"proposal_sql",proposedSql));
        return number(row,"id");
    }
}
