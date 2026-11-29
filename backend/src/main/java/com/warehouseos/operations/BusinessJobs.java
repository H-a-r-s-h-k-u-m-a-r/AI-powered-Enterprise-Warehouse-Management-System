package com.warehouseos.operations;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static com.warehouseos.inbound.OpsDatabase.*;

@Configuration(proxyBeanMethods=false)
@Profile("local")
class BusinessJobs {
    @Bean JobHandlers.Handler reservationExpiry(OpsDatabase db,OperationsHttp http) {
        return new BusinessJob("RESERVATION_EXPIRY",work -> {
            var scope=work.scope();
            var expired=db.rows("""
                    SELECT r.id,r.version FROM inventory.reservation r JOIN inventory.demand_reference d ON d.id=r.demand_id
                    WHERE r.tenant_id=:tenant_id AND r.warehouse_id=:warehouse_id AND r.status='ACTIVE'
                      AND r.expires_at<=statement_timestamp() AND d.source<>'WAVE' ORDER BY r.expires_at,r.id LIMIT 30
                    """,scope,Map.of());
            if (expired.isEmpty()) return 0;
            String token=http.workerToken();
            long released=0;
            for (var row:expired) {
                var response=http.business("POST",InboundProcessing.path("inventory",scope)+"/reservations/"+row.get("id")+"/expire",
                        null,token,null,row.get("version").toString());
                if (response.success()) released++;
                else if (!List.of(404,409,412).contains(response.status())) throw new IOException("RESERVATION_EXPIRY_REJECTED");
            }
            return released;
        });
    }

    @Bean JobHandlers.Handler eligibilityRefresh(OpsDatabase db,OperationsHttp http,ObjectMapper json) {
        return new BusinessJob("ELIGIBILITY_REFRESH",work -> {
            var scope=work.scope();
            var orders=db.rows("""
                    SELECT o.id FROM outbound.outbound_order o
                    WHERE o.tenant_id=:tenant_id AND o.warehouse_id=:warehouse_id AND o.status='OPEN'
                    ORDER BY (SELECT max(e.created_at) FROM outbound.order_eligibility_result e WHERE e.order_id=o.id)
                        NULLS FIRST,o.id LIMIT 30
                    """,scope,Map.of()).stream().map(row->row.get("id")).toList();
            if (orders.isEmpty()) return 0;
            var response=http.business("POST",InboundProcessing.path("outbound",scope)+"/eligibility",
                    json.writeValueAsString(Map.of("orderIds",orders)),http.workerToken(),null,null);
            if (!response.success()) throw new IOException("ELIGIBILITY_REFRESH_REJECTED");
            return orders.size();
        });
    }

    @Bean JobHandlers.Handler automationMonitor(OperationsHttp http,ObjectMapper json) {
        return new BusinessJob("AUTOMATION_MONITOR",work -> {
            var response=http.business("POST",InboundProcessing.path("automation",work.scope())+"/diagnostics/scheduled-sweep",
                    null,http.workerToken(),null,null);
            if (!response.success()) throw new IOException("AUTOMATION_MONITOR_REJECTED");
            return json.readTree(response.body()).path("examined").asLong();
        });
    }

    private interface WorkCommand {
        long execute(JobHandlers.Work work) throws InterruptedException,IOException;
    }
    private record BusinessJob(String type,WorkCommand command) implements JobHandlers.Handler {
        @Override public void validate(JsonNode parameters) { JobHandlers.emptyParameters(parameters); }
        @Override public long run(JobHandlers.Work work) throws InterruptedException {
            try {
                return command.execute(work);
            } catch (IOException unavailable) {
                throw new IllegalStateException("Business handler unavailable",unavailable);
            }
        }
    }
}
