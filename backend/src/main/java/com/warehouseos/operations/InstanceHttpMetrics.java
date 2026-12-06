package com.warehouseos.operations;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import org.springframework.context.annotation.Profile;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.stereotype.Component;

@Component
@Profile("local")
class InstanceHttpMetrics implements ObservationHandler<ServerRequestObservationContext> {
    private final MeterRegistry registry;
    private final Timer responses;
    private final Timer errors;

    InstanceHttpMetrics(MeterRegistry registry) {
        this.registry = registry;
        responses = registry.timer("warehouse.http.requests", "outcome", "non_error");
        errors = registry.timer("warehouse.http.requests", "outcome", "error");
    }

    @Override
    public boolean supportsContext(Observation.Context context) {
        return context instanceof ServerRequestObservationContext;
    }

    @Override
    public void onStart(ServerRequestObservationContext context) {
        context.put(InstanceHttpMetrics.class, Timer.start(registry));
    }

    @Override
    public void onStop(ServerRequestObservationContext context) {
        var response = context.getResponse();
        boolean failed = response == null ? context.getError() != null : response.getStatus() >= 400;
        Timer.Sample sample = context.getRequired(InstanceHttpMetrics.class);
        sample.stop(failed ? errors : responses);
    }

    Map<String, Object> snapshot() {
        long errorCount = errors.count();
        long count = responses.count() + errorCount;
        double totalMs = responses.totalTime(TimeUnit.MILLISECONDS) + errors.totalTime(TimeUnit.MILLISECONDS);
        return Map.of("requests", count, "errors", errorCount, "mean_ms", count == 0 ? 0 : totalMs / count,
                "max_ms", Math.max(responses.max(TimeUnit.MILLISECONDS), errors.max(TimeUnit.MILLISECONDS)));
    }
}
