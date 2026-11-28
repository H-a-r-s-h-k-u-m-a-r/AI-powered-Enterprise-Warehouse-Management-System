package com.warehouseos.copilot;

import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.invalid;

final class CopilotContract {
    private CopilotContract() {}
    enum Intent {LOOKUP,NAVIGATE,KNOWLEDGE,PROPOSAL,CLARIFY,REFUSE}
    record ToolCall(CopilotRegistry.Tool tool,Long reference,String code,String query,boolean today) {}
    record Navigation(CopilotRegistry.Route route,Long reference,String code,boolean today) {}
    record Proposal(CopilotRegistry.Action operation,long reference) {}
    record Plan(Intent intent,ToolCall tool,Navigation navigation,Proposal proposal,String clarification,
                String provider,String model,Integer inputTokens,Integer outputTokens) {}
    record Link(String identifier,String label,String href) {}
    record Evidence(String classification,String source,String reference,Map<String,String> values) {}
    record ToolOutcome(String tool,String status,long latencyMs,List<Evidence> evidence) {}
    record ProposedAction(String operation,String target,String permission,String effect,String status,Link review) {}
    record Reply(String requestId,String correlationId,String status,String category,String message,String interpretation,
                 String provider,String model,String errorCode,List<Evidence> evidence,Link navigation,ProposedAction proposal) {}

    static Plan parse(JsonNode result) {
        keys(result,"plan","provider","model","input_tokens","output_tokens");
        var body=result.path("plan");
        keys(body,"intent","tool","navigation","proposal","clarification");
        Intent intent=enumValue(Intent.class,text(body,"intent",false));
        var tool=body.path("tool");
        var navigation=body.path("navigation");
        var proposal=body.path("proposal");
        boolean hasTool=present(tool), hasNav=present(navigation), hasProposal=present(proposal);
        String clarification=text(body,"clarification",true);
        if ((intent==Intent.PROPOSAL)!=hasProposal || (intent==Intent.CLARIFY)!=(clarification!=null)
                || clarification!=null && !Set.of("TOPIC","TARGET").contains(clarification)
                || (intent==Intent.CLARIFY || intent==Intent.REFUSE) && (hasTool || hasNav)
                || intent==Intent.NAVIGATE && (!hasNav || hasTool)
                || (intent==Intent.LOOKUP || intent==Intent.KNOWLEDGE || intent==Intent.PROPOSAL) && !hasTool) {
            throw invalid("Invalid Copilot plan shape.");
        }
        ToolCall read=null;
        Navigation link=null;
        Proposal action=null;
        if (hasTool) {
            keys(tool,"tool","reference","code","query","time_range");
            var selected=enumValue(CopilotRegistry.Tool.class,text(tool,"tool",false));
            if ((intent==Intent.KNOWLEDGE)!=(selected==CopilotRegistry.Tool.KNOWLEDGE_SEARCH)) throw invalid("Invalid knowledge plan.");
            read=new ToolCall(selected,reference(tool),code(tool),query(tool),today(tool));
            selected.validate(read);
        }
        if (hasNav) {
            keys(navigation,"route","reference","code","time_range");
            link=new Navigation(enumValue(CopilotRegistry.Route.class,text(navigation,"route",false)),
                    reference(navigation),code(navigation),today(navigation));
        }
        if (hasProposal) {
            keys(proposal,"operation","reference");
            var actionType=enumValue(CopilotRegistry.Action.class,text(proposal,"operation",false));
            Long target=reference(proposal);
            if (read==null || target==null || actionType.tool!=read.tool() || !target.equals(read.reference())) {
                throw invalid("Action target must match its read-only evidence request.");
            }
            action=new Proposal(actionType,target);
        }
        String provider=text(result,"provider",false), model=text(result,"model",true);
        if (!Set.of("LOCAL","GEMINI").contains(provider) || "GEMINI".equals(provider)!=(model!=null)
                || model!=null && !model.matches("[A-Za-z0-9_.-]{1,80}")) throw invalid("Invalid provider evidence.");
        return new Plan(intent,read,link,action,clarification,provider,model,tokens(result,"input_tokens"),tokens(result,"output_tokens"));
    }

    private static void keys(JsonNode value,String... allowed) {
        var keys=Set.of(allowed);
        if (!value.isObject() || value.properties().stream().anyMatch(entry->!keys.contains(entry.getKey()))) {
            throw invalid("The Copilot returned fields outside its structured contract.");
        }
    }

    private static String text(JsonNode node,String field,boolean optional) {
        var value=node.path(field);
        if (optional && !present(value)) return null;
        if (!value.isString()) throw invalid("A Copilot field has the wrong type.");
        return value.asString();
    }

    private static Long reference(JsonNode node) {
        String value=text(node,"reference",true);
        if (value==null) return null;
        if (!value.matches("[1-9][0-9]{0,17}")) throw invalid("Invalid business reference.");
        return Long.valueOf(value);
    }

    private static String code(JsonNode node) {
        String value=text(node,"code",true);
        if (value!=null && !value.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,59}")) throw invalid("Invalid selection code.");
        return value;
    }

    private static String query(JsonNode node) {
        String value=text(node,"query",true);
        if (value!=null && !value.matches("[A-Za-z0-9 ._-]{1,80}")) throw invalid("Invalid knowledge query.");
        return value;
    }

    private static boolean today(JsonNode node) {
        String value=text(node,"time_range",true);
        if (value!=null && !"TODAY".equals(value)) throw invalid("Invalid time range.");
        return value!=null;
    }

    private static Integer tokens(JsonNode node,String field) {
        var value=node.path(field);
        if (!present(value)) return null;
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt()<0 || value.asInt()>1_000_000) {
            throw invalid("Invalid token usage.");
        }
        return value.asInt();
    }

    private static boolean present(JsonNode value) {return !value.isNull() && !value.isMissingNode();}

    private static <T extends Enum<T>> T enumValue(Class<T> type,String text) {
        try {return Enum.valueOf(type,text);}
        catch (IllegalArgumentException unknown) {throw invalid("The Copilot selected an unregistered operation.");}
    }
}
