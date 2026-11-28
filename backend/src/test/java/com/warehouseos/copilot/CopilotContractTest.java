package com.warehouseos.copilot;

import java.time.LocalDate;
import java.time.ZoneId;
import com.warehouseos.iam.Scope;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

class CopilotContractTest {
    private final ObjectMapper json=new ObjectMapper();
    private final Scope scope=new Scope(22L,23L,24L);
    private final ZoneId zone=ZoneId.of("Asia/Kolkata");
    private final LocalDate date=LocalDate.of(2026,11,28);

    @Test
    void validatesStructuredToolsAndKeepsTenantOutOfEngineArguments() {
        String valid="""
                {"provider":"LOCAL","plan":{"intent":"LOOKUP","tool":{"tool":"OUTBOUND_ORDERS","code":"R101"}}}
                """;
        var call=CopilotContract.parse(json.readTree(valid)).tool();
        assertThat(call.tool().path(scope,call,date,zone)).isEqualTo("/api/v1/outbound/tenants/22/warehouses/24/orders?size=5&route=R101");
        for (String forged : new String[]{
                valid.replace("OUTBOUND_ORDERS","ARBITRARY_SQL"),
                valid.replace("\"code\":\"R101\"","\"url\":\"https://example.com\""),
                valid.replace("\"R101\"","\"R101&tenant=33\""),
                valid.replace("\"code\":\"R101\"","\"reference\":123"),
                valid.replace("\"code\":\"R101\"","\"reference\":\"1234567890123456789\""),
                valid.replace("\"code\":\"R101\"","\"warehouse\":33")}) {
            assertThatThrownBy(()->CopilotContract.parse(json.readTree(forged))).isInstanceOf(ResponseStatusException.class);
        }
    }

    @Test
    void bindsProposalToTheExactEvidenceReference() {
        String payload="""
                {"provider":"LOCAL","plan":{"intent":"PROPOSAL","tool":{"tool":"JOB_EXECUTIONS","reference":"9"},
                "proposal":{"operation":"RETRY_JOB","reference":"10"}}}
                """;
        assertThatThrownBy(()->CopilotContract.parse(json.readTree(payload))).isInstanceOf(ResponseStatusException.class);
        assertThat(CopilotContract.parse(json.readTree(payload.replace("\"10\"","\"9\""))).proposal().reference()).isEqualTo(9L);
    }

    @Test
    void navigationBindsWarehouseLocalDateAndRejectsUnsupportedRecordParameters() {
        var route=CopilotRegistry.Route.INTEGRATION_INBOUND;
        var link=route.link(scope,new CopilotContract.Navigation(route,null,null,true),date,zone);
        assertThat(link.href()).contains("tenant=22&warehouse=24","2026-11-27T18:30:00Z","2026-11-28T18:30:00Z","DEAD_LETTER");
        var planner=CopilotRegistry.Route.OUTBOUND_WAVE_PLANNER;
        assertThatThrownBy(()->planner.link(scope,new CopilotContract.Navigation(planner,9L,null,false),date,zone))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void evidenceProjectionDiscardsUnregisteredFieldsAndMasksSecretValues() {
        var body=json.readTree("""
                {"id":"5","job_code":"HEALTH","result_code":"{\\"password\\":\\"synthetic test value\\"}","parameters":"private payload"}
                """);
        var evidence=CopilotService.project(CopilotRegistry.Tool.JOB_EXECUTIONS,body);
        assertThat(evidence.reference()).isEqualTo("5");
        assertThat(evidence.values()).containsEntry("job_code","HEALTH").doesNotContainKey("parameters");
        assertThat(evidence.values().get("result_code")).contains("[redacted]").doesNotContain("synthetic test value");
    }
}
