package com.warehouseos.operations;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.warehouseos.iam.Scope;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.invalid;

@Component
@Profile("local")
class JobHandlers {
    record Work(Scope scope, long executionId, java.util.UUID correlation, JsonNode parameters) {}
    interface Handler {
        String type();
        void validate(JsonNode parameters);
        long run(Work execution) throws InterruptedException;
    }

    private final Map<String, Handler> choices;

    JobHandlers(List<Handler> handlers) {
        var registered = new LinkedHashMap<String, Handler>();
        for (var handler : handlers) {
            if (registered.put(handler.type(), handler) != null) throw new IllegalStateException("Duplicate job handler");
        }
        choices = Map.copyOf(registered);
    }

    Handler get(String choice) {
        var handler = choices.get(choice);
        if (handler == null) throw invalid("Choose an installed job handler.");
        return handler;
    }

    List<String> types() {
        return choices.keySet().stream().sorted().toList();
    }

    static void emptyParameters(JsonNode input) {
        if (!input.isObject() || !input.isEmpty()) throw invalid("This job handler accepts an empty parameter object.");
    }
}
