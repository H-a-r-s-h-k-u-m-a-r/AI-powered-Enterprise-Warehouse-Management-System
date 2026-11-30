package com.warehouseos.operations;

import java.util.Map;
import com.warehouseos.administration.EnterpriseSettings;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;

@Component
@Profile("local")
class OperationalRetention implements JobHandlers.Handler {
    private final OpsDatabase db;
    private final EnterpriseSettings settings;
    OperationalRetention(OpsDatabase db, EnterpriseSettings settings) { this.db=db; this.settings=settings; }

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

    @Transactional(readOnly=true, timeout=4)
    public Map<String,Object> preview(long tenant,long warehouse,Integer requestedDays) {
        var scope=db.scope(tenant,warehouse,"console.job.manage");
        if (!settings.retentionPreviewEnabled(scope)) throw new CatalogNotFound("Retention preview");
        int days=requestedDays==null?settings.operationalRetentionDays(scope):requestedDays;
        var eligible=db.count("""
                SELECT count(*) FROM (
                    SELECT id FROM monitoring.operational_log
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                      AND created_at<statement_timestamp()-make_interval(days=>:days)
                    ORDER BY created_at,id LIMIT 201
                ) AS candidate
                """,scope,v("days",days));
        return v("days",days,"batch_limit",200,"eligible_in_next_batch",Math.min(eligible,200),
                "additional_candidates",eligible>200,"mode","PREVIEW");
    }
}
