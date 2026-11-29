package com.warehouseos.copilot;

import java.util.List;
import java.util.Map;

import com.warehouseos.iam.Scope;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import static com.warehouseos.inbound.OpsDatabase.v;

@Component
@Profile("local")
public class RecoverySuggestionGateway {
    private final SupportDiagnostics support;
    private final CopilotTransport transport;

    RecoverySuggestionGateway(SupportDiagnostics support,CopilotTransport transport) {
        this.support=support;
        this.transport=transport;
    }

    public record Result(JsonNode body,String error,int latencyMs) {}

    public Result suggest(Scope scope,List<Map<String,Object>> candidates) {
        if (!support.allowsModel(scope)) return new Result(null,"PROVIDER_UNCONFIGURED",0);
        long start=System.nanoTime();
        try {
            return new Result(transport.suggestRecovery(v("candidates",candidates)),null,elapsed(start));
        } catch (CopilotTransport.Failure failure) {
            return new Result(null,failure.code,elapsed(start));
        }
    }

    private static int elapsed(long start) {
        return (int)((System.nanoTime()-start)/1_000_000);
    }
}
