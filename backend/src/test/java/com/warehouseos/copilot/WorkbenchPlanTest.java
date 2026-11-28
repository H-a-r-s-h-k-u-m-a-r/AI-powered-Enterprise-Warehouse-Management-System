package com.warehouseos.copilot;

import java.sql.Statement;
import java.util.List;
import java.util.Map;
import com.warehouseos.iam.Scope;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkbenchPlanTest {
    private final ObjectMapper json=new ObjectMapper();
    private final WorkbenchCatalog.Snapshot catalog=new WorkbenchCatalog.Snapshot("fixture",List.of(
            new WorkbenchCatalog.Relation("job_executions","scheduler.job_execution","Jobs","fixture",List.of(
                    new WorkbenchCatalog.Column("id","bigint",false,"Execution ID"),
                    new WorkbenchCatalog.Column("status","character varying(20)",false,"Lifecycle status")
            ),List.of(),List.of())),List.of(),List.of(),List.of());
    private static final String VALID="""
            {"relation":"job_executions","columns":["id"],"count":false,
             "filters":[{"column":"status","operation":"EQ","parameter":"value"}],"order":[],"limit":4}
            """;

    @Test
    void reconstructsSqlAndTreatsAFilterAsData() {
        String value="x' OR 'x'='x";
        var plan=WorkbenchPlan.compile(json.readTree(VALID),json,catalog,Map.of("value",value));
        assertThat(plan.sql()).isEqualTo("SELECT \"id\" FROM \"diagnostics\".\"job_executions\" WHERE \"status\" = ? LIMIT 4");
        assertThat(plan.sql()).doesNotContain(value);
        assertThat(plan.values()).containsExactly(value);
    }

    @Test
    void rejectsForgedRelationsColumnsOperatorsAndTypesFromTheEngine() {
        for (var invalid:List.of(VALID.replace("job_executions","pg_class"),VALID.replace("\"id\"","\"parameters\""),
                VALID.replace("\"EQ\"","\"TRUE\""),VALID.replace("\"limit\":4","\"limit\":400"))) {
            assertThatThrownBy(()->WorkbenchPlan.compile(json.readTree(invalid),json,catalog,Map.of("value","FAILED")))
                    .isInstanceOf(ResponseStatusException.class);
        }
        assertThatThrownBy(()->WorkbenchPlan.compile(json.readTree(VALID.replace("\"column\":\"status\"","\"column\":\"id\"")),
                json,catalog,Map.of("value","outside numeric type"))).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void cancellationSignalsTheActiveJdbcStatementAndPreventsTheNextStage() throws Exception {
        var active=new WorkbenchExecution.Active(new Scope(1L,2L,3L),4L);
        var statement=mock(Statement.class);
        active.attach(statement);
        active.cancel();
        verify(statement).cancel();
        assertThatThrownBy(()->active.attach(mock(Statement.class))).isInstanceOf(WorkbenchExecution.Rejected.class)
                .hasMessage("CANCELLED");
    }
}
