package com.warehouseos.copilot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.copilot.CopilotContract.*;

@Service
@Profile("local")
class CopilotService {
    private final CopilotStore store;
    private final CopilotTransport transport;
    private final KnowledgeCenter knowledge;
    private final OpsDatabase db;
    private final WorkbenchCatalog workbench;

    CopilotService(CopilotStore store,CopilotTransport transport,KnowledgeCenter knowledge,OpsDatabase db,WorkbenchCatalog workbench) {
        this.store=store;this.transport=transport;this.knowledge=knowledge;this.db=db;this.workbench=workbench;
    }

    Reply send(long tenant,long warehouse,long conversation,CopilotStore.Input input) {
        var turn=store.begin(tenant,warehouse,conversation,input);
        if (turn.cached()!=null) return turn.cached();
        long start=System.nanoTime();
        Plan plan=null;
        ToolOutcome run=null;
        String error=null;
        Reply reply;
        try {
            plan=transport.plan(turn.input());
            boolean empty=plan.intent()==Intent.REFUSE || plan.intent()==Intent.CLARIFY;
            if (!plan.provider().equals(empty?"LOCAL":turn.input().get("provider"))) {
                throw new CopilotTransport.Failure("INVALID_PROVIDER_EVIDENCE");
            }
            Link link=navigation(turn,plan.navigation());
            if (plan.tool()!=null) run=read(turn,plan.tool());
            reply=answer(turn,plan,run,link);
        } catch (CopilotTransport.Failure unavailable) {
            error=unavailable.code;
            reply=failure(turn,error);
        } catch (ResponseStatusException invalid) {
            error="INVALID_ENGINE_PLAN";
            reply=failure(turn,error);
        }
        if (error!=null && run==null && error.startsWith("INVALID")) {
            run=new ToolOutcome("ENGINE_PLAN","INVALID",elapsed(start),List.of());
        }
        return store.finish(turn,plan,run,reply,elapsed(start));
    }

    List<Map<String,Object>> tools(long tenant,long warehouse) {
        var scope=db.scope(tenant,warehouse,CopilotStore.USE);
        return db.rows("SELECT * FROM ai.tool_definition ORDER BY code",scope,Map.of()).stream()
                .filter(row->registered(scope,CopilotRegistry.Tool.valueOf((String)row.get("code"))))
                .map(row->{
                    var tool=CopilotRegistry.Tool.valueOf((String)row.get("code"));
                    var result=OpsDatabase.present(row);
                    result.put("scope",tool.instance()?"INSTANCE":"TENANT_AND_WAREHOUSE");
                    result.put("outputFields",tool.fields);
                    result.put("requiredPermission",tool.permission);
                    result.put("supportsReference",tool.detail || hasParentFilter(tool));
                    result.put("supportsToday",tool==CopilotRegistry.Tool.FAILED_JOBS || tool==CopilotRegistry.Tool.INTEGRATION_TRANSACTIONS);
                    return result;
                }).toList();
    }

    private Link navigation(CopilotStore.Turn turn,Navigation nav) {
        if (nav==null) return null;
        var link=nav.route().link(turn.scope(),nav,turn.date(),turn.zone());
        return nav.route().permitted(db,turn.scope())?link:null;
    }

    private boolean registered(Scope scope,CopilotRegistry.Tool tool) {
        if (!tool.sourceAllowed(db,scope) || tool!=CopilotRegistry.Tool.KNOWLEDGE_SEARCH && !db.can(scope,CopilotStore.TOOLS)) return false;
        return db.count("SELECT count(*) FROM ai.tool_definition WHERE code=:code AND permission_code=:permission",
                scope,OpsDatabase.v("code",tool.name(),"permission",tool.permission))==1;
    }

    private ToolOutcome read(CopilotStore.Turn turn,ToolCall call) {
        var tool=call.tool();
        long start=System.nanoTime();
        if (!registered(turn.scope(),tool)) return new ToolOutcome(tool.name(),"DENIED",elapsed(start),List.of());
        try {
            if (tool==CopilotRegistry.Tool.KNOWLEDGE_SEARCH) {
                var hits=knowledge.retrieve(turn.scope(),call.query()).stream().map(hit->new Evidence("KNOWLEDGE",tool.name(),
                        Long.toString(hit.id()),Map.of("title",hit.title(),"source_reference",hit.source(),
                                "revision",hit.revision(),"ordinal",hit.ordinal(),"excerpt",hit.excerpt()))).toList();
                return new ToolOutcome(tool.name(),"SUCCEEDED",elapsed(start),hits);
            }
            if (tool.workbench()) {
                var snapshot=workbench.list(turn.scope());
                var evidence=tool==CopilotRegistry.Tool.WORKBENCH_METADATA
                        ?snapshot.relations().stream().filter(row->call.code()==null || row.name().equalsIgnoreCase(call.code()))
                            .limit(5).map(row->new Evidence("DIAGNOSTIC",tool.name(),null,Map.of(
                                "relation",row.name(),"description",row.description(),"columns",
                                String.join(", ",row.columns().stream().map(WorkbenchCatalog.Column::name).toList())))).toList()
                        :workbench.templates(turn.scope(),snapshot).stream().limit(5)
                            .map(row->new Evidence("DIAGNOSTIC",tool.name(),null,
                                Map.of("relation",row.relation(),"code",row.code(),"purpose",row.purpose()))).toList();
                return new ToolOutcome(tool.name(),"SUCCEEDED",elapsed(start),evidence);
            }
            var data=transport.businessRead(tool.path(turn.scope(),call,turn.date(),turn.zone()));
            String status=switch(data.status()) {
                case 200,404 -> "SUCCEEDED";
                case 401,403 -> "DENIED";
                default -> "FAILED";
            };
            List<Evidence> rows=new ArrayList<>();
            if (data.status()==200) {
                var items=data.body().path("items");
                if (items.isArray()) {
                    for (var item:items) {
                        if (rows.size()==5) break;
                        var evidence=project(tool,item);
                        if (evidence!=null) rows.add(evidence);
                    }
                } else {
                    var evidence=project(tool,data.body());
                    if (evidence!=null) rows.add(evidence);
                }
            }
            return new ToolOutcome(tool.name(),status,elapsed(start),List.copyOf(rows));
        } catch (CopilotTransport.Failure failure) {
            return new ToolOutcome(tool.name(),failure.code.endsWith("TIMEOUT")?"TIMEOUT":"FAILED",elapsed(start),List.of());
        } catch (org.springframework.security.access.AccessDeniedException denied) {
            return new ToolOutcome(tool.name(),"DENIED",elapsed(start),List.of());
        }
    }

    static Evidence project(CopilotRegistry.Tool tool,JsonNode item) {
        var fields=new LinkedHashMap<String,String>();
        for (var name:tool.fields) {
            var node=item.path(name);
            if (node.isString() || node.isNumber() || node.isBoolean()) {
                fields.put(name,CopilotRedaction.text(node.asString(),140));
            }
        }
        if (fields.isEmpty()) return null;
        String id=item.path("id").asString("");
        return new Evidence(tool.classification,tool.name(),id.matches("[1-9][0-9]{0,17}")?id:null,fields);
    }

    private Reply answer(CopilotStore.Turn turn,Plan plan,ToolOutcome run,Link link) {
        if (plan.intent()==Intent.REFUSE) return result(turn,plan,"COMPLETED","REFUSED","This request is outside the Copilot tool and navigation policy.",null,null,List.of(),null,null);
        if (plan.intent()==Intent.CLARIFY) return result(turn,plan,"COMPLETED","CLARIFICATION",
                "TARGET".equals(plan.clarification())?"Which record should be reviewed? Include its numeric reference, such as #123."
                        :"Which business record, operational page or approved procedure should I look up?",
                null,null,List.of(),null,null);
        if (run==null) return result(turn,plan,"COMPLETED",link==null?"UNKNOWN":"NAVIGATION",
                link==null?"Access to the requested page is unavailable in this warehouse.":"The requested workspace is available.",
                null,link==null?"NAVIGATION_DENIED":null,List.of(),link,null);
        if (!"SUCCEEDED".equals(run.status())) {
            boolean denied="DENIED".equals(run.status());
            return result(turn,plan,denied?"COMPLETED":"FAILED","UNKNOWN",
                    denied?"Access to the requested evidence is unavailable in this warehouse.":"The registered source could not return evidence.",
                    null,denied?"TOOL_DENIED":"TOOL_"+run.status(),List.of(),null,null);
        }
        if (run.evidence().isEmpty()) return result(turn,plan,"COMPLETED","UNKNOWN","No matching evidence was returned for the current warehouse and filters.",
                null,null,List.of(),link,null);
        var requested=plan.proposal();
        ProposedAction proposed=null;
        if (requested!=null) {
            var operation=requested.operation();
            String reference=Long.toString(requested.reference());
            if (db.can(turn.scope(),CopilotStore.PROPOSE) && db.can(turn.scope(),operation.permission)
                    && run.evidence().stream().anyMatch(evidence->reference.equals(evidence.reference())
                            && operation.acceptsEvidence(evidence.values().get("status")))) {
                var review=navigation(turn,new Navigation(operation.route,requested.reference(),null,false));
                if (review!=null) proposed=new ProposedAction(operation.name(),reference,operation.permission,
                        operation.effect,"REVIEW_ONLY",review);
            }
        }
        String evidenceType=run.evidence().getFirst().classification();
        String category=proposed!=null?"PROPOSED_ACTION":switch(evidenceType) {
            case "DIAGNOSTIC" -> "DETERMINISTIC_FINDING";
            case "KNOWLEDGE" -> "KNOWLEDGE_CITATION";
            default -> "VERIFIED_FACTS";
        };
        String message=proposed!=null?"A review-only proposal is ready. No business command was sent.":requested!=null
                ?"The source returned evidence, but an authorized proposal could not be formed."
                :switch(evidenceType) {
                    case "DIAGNOSTIC" -> "These findings come from the registered operational checks. They do not establish a root cause.";
                    case "KNOWLEDGE" -> "These excerpts come from approved, versioned warehouse documents.";
                    default -> "These records were returned by the authorized warehouse service.";
                };
        String interpretation=plan.model()==null?null:"Gemini verified the fixed routing labels. The evidence below comes from WarehouseOS.";
        return result(turn,plan,"COMPLETED",category,message,interpretation,
                requested!=null && proposed==null?"PROPOSAL_UNAVAILABLE":null,run.evidence(),link,proposed);
    }

    private static Reply failure(CopilotStore.Turn turn,String code) {
        return new Reply(Long.toString(turn.id()),turn.correlation().toString(),"FAILED","UNKNOWN",
                "The Copilot could not complete this turn. Use the correlation ID to investigate.",null,
                "UNAVAILABLE",null,code,List.of(),null,null);
    }

    private static Reply result(CopilotStore.Turn turn,Plan plan,String status,String category,String message,
            String interpretation,String error,List<Evidence> rows,Link link,ProposedAction proposal) {
        return new Reply(Long.toString(turn.id()),turn.correlation().toString(),status,category,message,interpretation,
                plan.provider(),plan.model(),error,rows,link,proposal);
    }

    static boolean hasParentFilter(CopilotRegistry.Tool tool) {
        return List.of(CopilotRegistry.Tool.INVENTORY_DISCREPANCIES,CopilotRegistry.Tool.EXECUTION_FINDINGS,
                CopilotRegistry.Tool.SHIPPING_FINDINGS,CopilotRegistry.Tool.DELIVERY_ATTEMPTS).contains(tool);
    }

    private static long elapsed(long start) {return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);}
}
