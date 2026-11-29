package com.warehouseos.recovery;

import java.util.ArrayList;
import java.util.Map;

import com.warehouseos.copilot.RecoverySuggestionGateway;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import static com.warehouseos.inbound.OpsDatabase.number;
import static com.warehouseos.inbound.OpsDatabase.v;

@Service
@Profile("local")
class RecoverySuggestions {
    private static final String PROMPT_REVISION="recovery-selector-v1";
    private final RecoveryStore store;
    private final RecoverySuggestionGateway provider;
    private final OpsDatabase db;

    RecoverySuggestions(RecoveryStore store,RecoverySuggestionGateway provider,OpsDatabase db) {
        this.store=store;
        this.provider=provider;
        this.db=db;
    }

    Map<String,Object> suggest(Scope scope,long incident,long investigation) {
        var candidates=store.candidates(scope,incident,investigation);
        if (candidates.isEmpty()) return v("status","NO_ELIGIBLE_CANDIDATES");
        var signals=new ArrayList<Map<String,Object>>();
        for (var candidate:candidates) signals.add(v("ordinal",signals.size()+1,"action",candidate.get("action")));
        var reply=provider.suggest(scope,signals);
        if (reply.error()!=null) return v("status",reply.error(),"latencyMs",reply.latencyMs());
        var body=reply.body();
        var model=body.path("model").asString("");
        var draft=body.path("draft");
        var selection=draft.path("selection");
        if (!body.isObject() || body.size()!=2 || !draft.isObject() || draft.size()!=1 || !model.matches("gemini-[a-z0-9][a-z0-9.-]{0,72}")) {
            return v("status","PROVIDER_INVALID_OUTPUT","latencyMs",reply.latencyMs());
        }
        if (selection.isNull()) return v("status","ABSTAINED","model",model,"latencyMs",reply.latencyMs());
        int ordinal=selection.path("ordinal").isInt()?selection.path("ordinal").intValue():0;
        if (!selection.isObject() || selection.size()!=2 || ordinal<1 || ordinal>candidates.size()
                || !candidates.get(ordinal-1).get("action").equals(selection.path("action").asString(""))) {
            return v("status","PROVIDER_INVALID_OUTPUT","latencyMs",reply.latencyMs());
        }
        var selected=candidates.get(ordinal-1);
        var action=RecoveryAction.valueOf((String)selected.get("action"));
        long evidence=Long.parseLong((String)selected.get("evidenceId"));
        store.investigation(scope,incident,investigation);
        var step=store.prepare(scope,investigation,new RecoveryStore.Choice(action,evidence));
        var row=db.insert("recovery.suggestion",scope,v("investigation_id",investigation,"evidence_id",step.evidence(),
                "action",action.name(),"actor_id",db.actor(),"model",model,"prompt_revision",PROMPT_REVISION,
                "latency_ms",reply.latencyMs(),"correlation_id",db.correlation()));
        var current=v("action",action.name(),"evidenceId",Long.toString(step.evidence()),"targetId",Long.toString(step.target()),
                "targetVersion",Long.toString(step.version()),"risk",RecoveryAction.riskName(step.policy().risk()));
        return v("status","SUGGESTED","id",Long.toString(number(row,"id")),"candidate",current,"model",model,
                "promptRevision",PROMPT_REVISION,"latencyMs",reply.latencyMs());
    }
}
