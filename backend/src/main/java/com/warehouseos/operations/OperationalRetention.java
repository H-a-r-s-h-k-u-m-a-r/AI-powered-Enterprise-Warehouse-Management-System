package com.warehouseos.operations;

import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;

@Component
@Profile("local")
class OperationalRetention implements JobHandlers.Handler {
    private final OpsDatabase db;
    OperationalRetention(OpsDatabase db) { this.db=db; }

    @Override
    public String type() { return "OPERATIONAL_RETENTION"; }

    @Override
    public void validate(JsonNode parameters) {
        var days=parameters.get("days");
        if (!parameters.isObject() || parameters.size()!=1 || days==null || !days.isIntegralNumber()
                || !days.canConvertToInt() || days.asInt()<30 || days.asInt()>3650) {
            throw invalid("Retention needs a days value from 30 to 3650.");
        }
    }

    @Override
    public long run(JobHandlers.Work execution) {
        return db.count("SELECT monitoring.archive_logs(:tenant_id,:warehouse_id,:days)",
                execution.scope(),v("days",execution.parameters().get("days").asInt()));
    }
}
