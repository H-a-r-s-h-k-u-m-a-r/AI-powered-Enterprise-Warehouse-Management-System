package com.warehouseos.copilot;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class CopilotStore {
    static final String USE="ai.copilot.use", MANAGE="ai.conversation.manage", TOOLS="ai.tools.read",
            CONFIGURE="ai.configure", PROPOSE="ai.propose", AUDIT="ai.audit.read";
    private static final String CONVERSATION="ai.conversation";
    private static final String PROMPT="warehouse-intent-v1";

    record Conversation(@NotBlank @Size(max=100) String title) {}
    record Input(@NotNull UUID key,@NotBlank @Size(max=1200) String message,CopilotRegistry.Route route,
                 @Positive @Max(999999999999999999L) Long reference,@Pattern(regexp="[A-Za-z0-9][A-Za-z0-9_.-]{0,59}") String code,
                 Boolean insight,Boolean external) {}
    record Configuration(@NotBlank @Pattern(regexp="LOCAL|GEMINI") String provider,
                         @NotNull Boolean allowExternalClassification) {}
    record Feedback(@NotBlank @Pattern(regexp="HELPFUL|UNHELPFUL") String rating) {}
    record Turn(Scope scope,long conversation,long id,UUID correlation,LocalDate date,ZoneId zone,
                Map<String,Object> input,CopilotContract.Reply cached) {}

    private final OpsDatabase db;
    private final KnowledgeCenter knowledge;
    private final ObjectMapper json;
    private final WorkbenchCatalog workbench;

    CopilotStore(OpsDatabase db,KnowledgeCenter knowledge,ObjectMapper json,WorkbenchCatalog workbench) {
        this.db=db;this.knowledge=knowledge;this.json=json;this.workbench=workbench;
    }

    Scope chat(long tenant,long warehouse) {
        db.scope(tenant,warehouse,USE);
        return db.scope(tenant,warehouse,MANAGE);
    }

    Map<String,Object> own(Scope scope,long id) {
        return db.one("""
                SELECT * FROM ai.conversation WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id
                  AND owner_id=:actor AND deleted_at IS NULL AND expires_at>statement_timestamp()
                """,scope,v("id",id,"actor",db.actor()),"Conversation");
    }

    @Transactional
    public Map<String,Object> create(long tenant,long warehouse,Conversation input) {
        var scope=chat(tenant,warehouse);
        db.lock(scope);
        if (db.count("""
                SELECT count(*) FROM ai.conversation WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND owner_id=:actor AND deleted_at IS NULL AND expires_at>statement_timestamp()
                """,scope,v("actor",db.actor()))>=50) throw conflict("This warehouse already has 50 active conversations for this operator.");
        String title=CopilotRedaction.text(input.title(),100);
        if (title.isBlank()) throw invalid("Supply a readable conversation title.");
        var created=db.insert(CONVERSATION,scope,v("title",title,"owner_id",db.actor()));
        db.audit("CREATE","copilot_conversation",scope,null,v("id",created.get("id"),"expires_at",created.get("expires_at")));
        return present(created);
    }

    @Transactional(readOnly=true)
    public ResultPage<Map<String,Object>> conversations(long tenant,long warehouse,CatalogPagination pagination) {
        var scope=chat(tenant,warehouse);
        var page=pagination.toPageRequest();
        var fields=v("actor",db.actor(),"size",page.getPageSize(),"offset",page.getOffset());
        String filter="""
                FROM ai.conversation WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND owner_id=:actor
                AND deleted_at IS NULL AND expires_at>statement_timestamp()
                """;
        var rows=db.rows("SELECT id,title,version,updated_at,expires_at "+filter+" ORDER BY updated_at DESC,id DESC LIMIT :size OFFSET :offset",scope,fields);
        return ResultPage.of(rows.stream().map(OpsDatabase::present).toList(),page,db.count("SELECT count(*) "+filter,scope,fields));
    }

    @Transactional(readOnly=true)
    public ResultPage<Map<String,Object>> history(long tenant,long warehouse,long conversation,CatalogPagination pagination) {
        var scope=chat(tenant,warehouse);
        own(scope,conversation);
        var page=pagination.toPageRequest();
        var args=v("id",conversation,"size",page.getPageSize(),"offset",page.getOffset());
        String filter=" FROM ai.message WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND conversation_id=:id";
        var rows=db.rows("SELECT id,role,content,request_id,created_at,structured::text AS reply"+filter
                +" ORDER BY id DESC LIMIT :size OFFSET :offset",scope,args);
        var items=rows.stream().map(row->{
            var message=present(row);
            if (row.get("reply") instanceof String document) {
                var reply=authorizeHistory(scope,parseReply(document));
                message.put("reply",reply);
                message.put("content",reply.message());
            }
            return message;
        }).toList();
        return ResultPage.of(items,page,db.count("SELECT count(*)"+filter,scope,args));
    }

    @Transactional
    public Turn begin(long tenant,long warehouse,long conversation,Input input) {
        var scope=chat(tenant,warehouse);
        db.lock(scope);
        own(scope,conversation);
        boolean insight=Boolean.TRUE.equals(input.insight());
        if (input.route()==null && (input.reference()!=null || input.code()!=null || insight)) {
            throw invalid("Select a registered page before supplying page context.");
        }
        if (input.route()!=null) {
            if (!input.route().permitted(db,scope)) {
                throw new org.springframework.security.access.AccessDeniedException("The registered page is unavailable.");
            }
            if (input.reference()!=null && !input.route().record || input.code()!=null && input.route().codeParameter==null) {
                throw invalid("The page does not accept those filters.");
            }
        }
        var config=configuration(scope);
        String provider="LOCAL";
        if (Boolean.TRUE.equals(input.external())) {
            if (config==null || !Boolean.TRUE.equals(config.get("allow_external_classification"))) {
                throw new org.springframework.security.access.AccessDeniedException("External classification is disabled for this warehouse.");
            }
            provider="GEMINI";
        }
        String message=CopilotRedaction.text(input.message(),1200);
        if (message.isBlank()) throw invalid("Supply readable message text.");
        var fingerprint=db.fingerprint(v("text",input.message(),"route",input.route(),"reference",input.reference(),"code",input.code(),
                "insight",insight,"provider",provider,"configuration",config==null?null:config.get("id")));
        var replay=db.optional("""
                SELECT r.fingerprint,m.structured::text AS reply FROM ai.request_context r
                LEFT JOIN ai.message m ON m.request_id=r.id AND m.role='ASSISTANT'
                WHERE r.tenant_id=:tenant_id AND r.warehouse_id=:warehouse_id AND r.conversation_id=:id AND r.client_key=:key
                """,scope,v("id",conversation,"key",input.key()));
        if (replay!=null) {
            if (!fingerprint.equals(replay.get("fingerprint"))) throw conflict("The request key identifies a different question.");
            if (replay.get("reply")==null) throw conflict("This request is already in progress or was interrupted.");
            return cached(scope,conversation,(String)replay.get("reply"));
        }
        if (insight && !"GEMINI".equals(provider)) {
            var existing=db.optional("""
                    SELECT m.structured::text AS reply FROM ai.request_context r
                    JOIN ai.message m ON m.request_id=r.id AND m.role='ASSISTANT'
                    WHERE r.tenant_id=:tenant_id AND r.warehouse_id=:warehouse_id AND r.conversation_id=:id
                       AND r.fingerprint=:fingerprint AND r.status='COMPLETED' AND r.finished_at>statement_timestamp()-interval '25 seconds'
                    ORDER BY r.id DESC LIMIT 1
                    """,scope,v("id",conversation,"fingerprint",fingerprint));
            if (existing!=null) return cached(scope,conversation,(String)existing.get("reply"));
        }
        db.execute("""
                UPDATE ai.request_context SET status='FAILED',error_code='TURN_LEASE_EXPIRED',finished_at=clock_timestamp()
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND conversation_id=:id AND status='RUNNING'
                   AND started_at<statement_timestamp()-interval '30 seconds'
                """,scope,v("id",conversation));
        if (db.count("""
                SELECT count(*) FROM ai.request_context WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND conversation_id=:id AND status='RUNNING'
                """,scope,v("id",conversation))>0) throw conflict("Wait for the current conversation turn to finish.");
        if (db.count("""
                SELECT count(*) FROM ai.request_context WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND actor_id=:actor AND started_at>statement_timestamp()-interval '1 minute'
                """,scope,v("actor",db.actor()))>=10) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"At most 10 Copilot turns per minute in this warehouse.");
        }
        var zone=ZoneId.of((String)db.one("""
                SELECT time_zone FROM config.outbound_policy_effective WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                """,scope,Map.of(),"Warehouse operating time zone").get("time_zone"));
        var date=LocalDate.now(zone);
        var route=input.route();
        Long reference=input.reference();
        if (!insight && reference==null && message.matches("(?is).*\\b(it|this|that)\\b.*")) {
            var latest=db.optional("""
                    SELECT structured::text AS reply FROM ai.message WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                        AND conversation_id=:id AND role='ASSISTANT' AND structured IS NOT NULL ORDER BY id DESC LIMIT 1
                    """,scope,v("id",conversation));
            if (latest!=null) {
                var previous=authorizeHistory(scope,parseReply((String)latest.get("reply")));
                if (previous.navigation()!=null && previous.evidence().size()==1
                        && previous.evidence().getFirst().reference()!=null) {
                    var prior=CopilotRegistry.Route.valueOf(previous.navigation().identifier());
                    if (route==null || route==prior) {
                        route=prior;
                        reference=Long.valueOf(previous.evidence().getFirst().reference());
                    }
                }
            }
        }
        var request=db.insert("ai.request_context",scope,v("conversation_id",conversation,"actor_id",db.actor(),"client_key",input.key(),
                "correlation_id",db.correlation(),"fingerprint",fingerprint,"context_route",route==null?null:route.name(),
                "context_reference",reference,"warehouse_date",date,"warehouse_zone",zone.getId(),"configuration_id",config==null?null:config.get("id"),
                "prompt_code",PROMPT,"status","RUNNING"));
        var id=number(request,"id");
        insertMessage(scope,conversation,id,"USER",message,null);
        db.audit("START","copilot_request",scope,null,v("id",id,"conversation_id",conversation,"prompt",PROMPT));
        return new Turn(scope,conversation,id,db.correlation(),date,zone,v("message",message,"provider",provider,"route",route,
                "reference",reference==null?null:reference.toString(),"insight",insight,"context_code",input.code()),null);
    }

    @Transactional
    public CopilotContract.Reply finish(Turn turn,CopilotContract.Plan plan,CopilotContract.ToolOutcome run,
            CopilotContract.Reply reply,long latency) {
        var scope=chat(turn.scope().tenantId(),turn.scope().warehouseId());
        db.lock(scope);
        var conversation=own(scope,turn.conversation());
        if (db.execute("""
                UPDATE ai.request_context SET status=:status,error_code=:error,latency_ms=:latency,finished_at=clock_timestamp()
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id AND status='RUNNING' AND actor_id=:actor
                """,scope,v("id",turn.id(),"actor",db.actor(),"status",reply.status(),"error",reply.errorCode(),"latency",latency))!=1) {
            throw conflict("This turn is no longer active.");
        }
        db.insert("ai.usage_record",scope,v("request_id",turn.id(),"provider",reply.provider(),"model",reply.model(),
                "input_tokens",plan==null?null:plan.inputTokens(),"output_tokens",plan==null?null:plan.outputTokens()));
        if (run!=null) persistTool(turn,run);
        if (reply.proposal()!=null) {
            var proposal=reply.proposal();
            db.insert("ai.action_proposal",scope,v("request_id",turn.id(),"operation",proposal.operation(),
                    "target_id",Long.valueOf(proposal.target()),"required_permission",proposal.permission(),"effect",proposal.effect()));
        }
        insertMessage(scope,turn.conversation(),turn.id(),"ASSISTANT",reply.message(),json.writeValueAsString(reply));
        db.revise(CONVERSATION,scope,conversation,v("updated_at",java.time.OffsetDateTime.now()));
        db.audit("FINISH","copilot_request",scope,null,v("id",turn.id(),"status",reply.status(),"provider",reply.provider(),
                "category",reply.category(),"error_code",reply.errorCode(),"latency_ms",latency));
        return reply;
    }

    @Transactional
    public void delete(long tenant,long warehouse,long id,String expected) {
        var scope=chat(tenant,warehouse);
        db.lock(scope);
        var row=own(scope,id);
        match(expected,number(row,"version"));
        erase(scope,row);
        db.audit("DELETE","copilot_conversation",scope,v("id",id),v("id",id,"content_removed",true));
    }

    @Transactional
    public Map<String,Object> retain(long tenant,long warehouse) {
        var scope=db.scope(tenant,warehouse,CONFIGURE);
        db.lock(scope);
        var expired=db.rows("""
                SELECT id,version FROM ai.conversation WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                 AND deleted_at IS NULL AND expires_at<=statement_timestamp() ORDER BY id LIMIT 50
                """,scope,Map.of());
        expired.forEach(row->{
            erase(scope,row);
            db.audit("EXPIRE","copilot_conversation",scope,null,v("id",row.get("id"),"content_removed",true));
        });
        return v("erased",expired.size());
    }

    private void erase(Scope scope,Map<String,Object> conversation) {
        db.revise(CONVERSATION,scope,conversation,v("deleted_at",java.time.OffsetDateTime.now()));
        db.count("SELECT ai.erase_conversation_content(:tenant_id,:warehouse_id,:id)",scope,v("id",conversation.get("id")));
    }

    @Transactional
    public Map<String,Object> feedback(long tenant,long warehouse,long conversation,long request,Feedback input) {
        var scope=chat(tenant,warehouse);
        db.lock(scope);
        own(scope,conversation);
        db.one("""
                SELECT id FROM ai.request_context WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id
                  AND conversation_id=:conversation AND actor_id=:actor AND status='COMPLETED'
                """,scope,v("id",request,"conversation",conversation,"actor",db.actor()),"Completed Copilot turn");
        var existing=db.optional("""
                SELECT * FROM ai.feedback WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND request_id=:id AND actor_id=:actor
                """,scope,v("id",request,"actor",db.actor()));
        if (existing!=null) {
            if (!input.rating().equals(existing.get("rating"))) throw conflict("This turn already has feedback.");
            return present(existing);
        }
        var rated=db.insert("ai.feedback",scope,v("request_id",request,"actor_id",db.actor(),"rating",input.rating()));
        db.audit("FEEDBACK","copilot_feedback",scope,null,rated);
        return present(rated);
    }

    @Transactional
    public Map<String,Object> configure(long tenant,long warehouse,String expected,Configuration input) {
        var scope=db.scope(tenant,warehouse,CONFIGURE);
        db.lock(scope);
        boolean external="GEMINI".equals(input.provider());
        if (external!=input.allowExternalClassification()) throw invalid("External provider selection needs explicit warehouse authorization.");
        var prior=configuration(scope);
        long revision=prior==null?0:number(prior,"revision");
        match(expected,revision);
        var row=db.insert("ai.model_configuration",scope,v("revision",revision+1,"provider",input.provider(),
                "allow_external_classification",external,"author_id",db.actor(),"correlation_id",db.correlation()));
        db.audit("CONFIGURE","copilot_model",scope,prior,row);
        return present(row);
    }

    @Transactional(readOnly=true)
    public Map<String,Object> config(long tenant,long warehouse) {
        var scope=db.scope(tenant,warehouse,USE);
        var previous=configuration(scope);
        return previous==null?v("provider","LOCAL","allow_external_classification",false,"revision","0"):present(previous);
    }

    boolean allowsExternal(Scope scope) {
        var latest=configuration(scope);
        return latest!=null && Boolean.TRUE.equals(latest.get("allow_external_classification"));
    }

    @Transactional(readOnly=true)
    public ResultPage<Map<String,Object>> audit(long tenant,long warehouse,CatalogPagination pagination) {
        var scope=db.scope(tenant,warehouse,AUDIT);
        var page=pagination.toPageRequest();
        var rows=db.rows("""
                SELECT r.id,r.conversation_id,r.actor_id,r.status,r.error_code,r.correlation_id,r.prompt_code,
                    r.latency_ms,r.started_at,u.provider,u.model,u.input_tokens,u.output_tokens,
                    (SELECT string_agg(t.tool_code||':'||t.status,', ' ORDER BY t.id)
                       FROM ai.tool_execution t WHERE t.request_id=r.id) AS tools,
                    (SELECT f.rating FROM ai.feedback f WHERE f.request_id=r.id FETCH FIRST 1 ROW ONLY) AS feedback
                FROM ai.request_context r LEFT JOIN ai.usage_record u ON u.request_id=r.id
                WHERE r.tenant_id=:tenant_id AND r.warehouse_id=:warehouse_id
                ORDER BY r.id DESC LIMIT :size OFFSET :offset
                """,scope,v("size",page.getPageSize(),"offset",page.getOffset()));
        return ResultPage.of(rows.stream().map(OpsDatabase::present).toList(),page,db.count(
                "SELECT count(*) FROM ai.request_context WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id",scope,Map.of()));
    }

    private void persistTool(Turn turn,CopilotContract.ToolOutcome run) {
        var scope=turn.scope();
        var execution=db.insert("ai.tool_execution",scope,v("request_id",turn.id(),"tool_code",run.tool(),"status",run.status(),
                "row_count",run.evidence().size(),"latency_ms",run.latencyMs()));
        var executionId=number(execution,"id");
        for (int index=0;index<run.evidence().size();index++) {
            var evidence=run.evidence().get(index);
            Long reference=evidence.reference()==null?null:Long.valueOf(evidence.reference());
            db.execute("""
                    INSERT INTO ai.response_evidence(tenant_id,warehouse_id,request_id,execution_id,ordinal,source_kind,reference_id,evidence)
                    VALUES (:tenant_id,:warehouse_id,:request,:execution,:ordinal,:kind,:reference,CAST(:evidence AS jsonb))
                    """,scope,v("request",turn.id(),"execution",executionId,"ordinal",index+1,"kind",evidence.classification(),
                    "reference",reference,"evidence",json.writeValueAsString(evidence.values())));
            if ("KNOWLEDGE".equals(evidence.classification()) && reference!=null) db.insert("knowledge.retrieval_history",scope,
                    v("request_id",turn.id(),"chunk_id",reference,"position",index+1));
        }
        db.audit("TOOL","copilot_tool_execution",scope,null,v("id",executionId,"request_id",turn.id(),"tool",run.tool(),"status",run.status()));
    }

    private void insertMessage(Scope scope,long conversation,long request,String role,String content,String document) {
        db.execute("""
                INSERT INTO ai.message(tenant_id,warehouse_id,conversation_id,request_id,role,content,structured)
                VALUES (:tenant_id,:warehouse_id,:conversation,:request,:role,:content,CAST(:structured AS jsonb))
                """,scope,v("conversation",conversation,"request",request,"role",role,"content",content,"structured",document));
    }

    private Map<String,Object> configuration(Scope scope) {
        return db.optional("""
                SELECT * FROM ai.model_configuration WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id ORDER BY revision DESC LIMIT 1
                """,scope,Map.of());
    }

    private Turn cached(Scope scope,long conversation,String stored) {
        return new Turn(scope,conversation,0,db.correlation(),null,null,null,authorizeHistory(scope,parseReply(stored)));
    }

    private CopilotContract.Reply parseReply(String stored) {return json.readValue(stored,CopilotContract.Reply.class);}

    private CopilotContract.Reply authorizeHistory(Scope scope,CopilotContract.Reply item) {
        boolean evidenceLost=item.evidence().stream().anyMatch(row->{
            var tool=CopilotRegistry.Tool.valueOf(row.source());
            if (tool==CopilotRegistry.Tool.SUPPORT_FINDINGS) return true;
            if (tool.workbench() && !workbench.visible(scope,row.values().get("relation"))) return true;
            return !tool.permitsEvidence(db,scope,row.values()) || (tool==CopilotRegistry.Tool.KNOWLEDGE_SEARCH
                    ?row.reference()==null || !knowledge.canReadChunk(scope,Long.parseLong(row.reference())):!db.can(scope,TOOLS));
        });
        var navigation=item.navigation();
        var proposal=item.proposal();
        boolean restricted=evidenceLost || navigation!=null && !CopilotRegistry.Route.valueOf(navigation.identifier()).permitted(db,scope)
                || proposal!=null && (!db.can(scope,PROPOSE) || !db.can(scope,proposal.permission()));
        return restricted?new CopilotContract.Reply(item.requestId(),item.correlationId(),item.status(),"UNKNOWN",
                "The evidence or navigation is no longer authorized.",null,item.provider(),item.model(),null,List.of(),null,null):item;
    }
}
