package com.warehouseos.copilot;

import java.util.Map;

import com.warehouseos.iam.Scope;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
@Profile("local")
public class PredictionGateway {
    public enum Operation {
        SYNTHETIC("synthetic"), FORECAST("forecast"), TRAIN_WAVE("train-wave"), WAVE("wave"),
        INVENTORY("inventory"), SHIPMENT("shipment"), MONITOR("monitor"), LABOR("labor"), EXPLAIN("explain");
        private final String path;
        Operation(String path) { this.path=path; }
    }

    public record Result(JsonNode body,String error,int latencyMs) {}

    private final CopilotTransport transport;
    private final SupportDiagnostics policy;

    PredictionGateway(CopilotTransport transport, SupportDiagnostics policy) {
        this.transport=transport;
        this.policy=policy;
    }

    public Result run(Scope scope, Operation operation, Map<String,Object> parameters) {
        if (operation==Operation.EXPLAIN && !policy.allowsModel(scope)) {
            return new Result(null,"PROVIDER_UNCONFIGURED",0);
        }
        long started=System.nanoTime();
        try {
            return new Result(transport.predict(parameters,operation.path),null,elapsed(started));
        } catch (CopilotTransport.Failure failure) {
            return new Result(null,failure.code,elapsed(started));
        }
    }

    private static int elapsed(long started) {
        return (int)((System.nanoTime()-started)/1_000_000);
    }
}
