package com.warehouseos;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.UUID;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "WAREHOUSE_TEST_POSTGRES", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
class LocalPostgresTest {

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.require(registry);
    }

    @Autowired
    private JdbcTemplate jdbc;

    @LocalServerPort
    private int port;

    @Test
    void appliesMigrationsAndSeparatesRuntimePrivileges() throws Exception {
        assertThat(jdbc.queryForObject(
                "SELECT rolsuper FROM pg_roles WHERE rolname = current_user", Boolean.class)).isFalse();
        assertThat(jdbc.queryForObject("SELECT current_user", String.class)).isEqualTo("warehouse_runtime");
        assertThat(jdbc.queryForObject("""
                SELECT NOT has_schema_privilege(current_user, 'warehouseos_meta', 'USAGE')
                   AND NOT has_schema_privilege(current_user, 'iam', 'CREATE')
                   AND has_table_privilege(current_user, 'audit.audit_event', 'INSERT')
                   AND NOT has_table_privilege(current_user, 'audit.audit_event', 'UPDATE')
                   AND NOT has_table_privilege(current_user, 'audit.entity_change', 'DELETE')
                   AND NOT has_table_privilege(current_user, 'audit.security_event', 'TRUNCATE')
                """, Boolean.class)).isTrue();

        try (var migration = DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"),
                     System.getenv("WAREHOUSE_MIGRATION_USER"), System.getenv("WAREHOUSE_MIGRATION_PASSWORD"));
                var statement = migration.createStatement();
                var rows = statement.executeQuery("""
                        SELECT version FROM warehouseos_meta.flyway_schema_history
                        WHERE success AND version IS NOT NULL
                        """)) {
            var applied = new ArrayList<String>();
            while (rows.next()) applied.add(rows.getString(1));
            assertThat(applied).contains("1", "2", "3", "4", "5");
        }
        assertThat(jdbc.queryForList("""
                SELECT nspname FROM pg_namespace WHERE nspname IN ('tenant', 'facility', 'master', 'config', 'audit', 'iam')
                """, String.class)).containsExactlyInAnyOrder("tenant", "facility", "master", "config", "audit", "iam");
    }

    @Test
    void protectsScopedSupportTablesFromTheDiagnosticLoginAndHistoryEdits() {
        assertThat(jdbc.queryForObject("""
                SELECT NOT has_schema_privilege('warehouse_diagnostics','support','USAGE')
                   AND NOT has_schema_privilege(current_user,'support','CREATE')
                   AND has_table_privilege(current_user,'support.timeline','INSERT')
                   AND NOT has_table_privilege(current_user,'support.timeline','DELETE')
                   AND NOT has_table_privilege(current_user,'support.evidence','UPDATE')
                   AND NOT has_table_privilege(current_user,'support.article','UPDATE')
                   AND NOT has_column_privilege(current_user,'support.incident','tenant_id','UPDATE')
                """, Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM support.category",Long.class)).isEqualTo(18);
    }

    @Test
    void restrictsRecoveryRegistryAndProtectsDecisionAndExecutionHistory() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM recovery.action_registry",Long.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("""
                SELECT NOT has_schema_privilege('warehouse_diagnostics','recovery','USAGE')
                   AND NOT has_table_privilege(current_user,'recovery.action_registry','INSERT')
                   AND NOT has_table_privilege(current_user,'recovery.plan_step','UPDATE')
                   AND NOT has_table_privilege(current_user,'recovery.approval','UPDATE')
                   AND NOT has_table_privilege(current_user,'recovery.attempt','DELETE')
                   AND NOT has_table_privilege(current_user,'recovery.receipt','UPDATE')
                   AND NOT has_table_privilege(current_user,'recovery.history','DELETE')
                """,Boolean.class)).isTrue();
    }

    @Test
    void protectsPredictiveHistoryAndModelRegistry() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM prediction.model_version",Long.class)).isEqualTo(9);
        assertThat(jdbc.queryForObject("""
                SELECT NOT has_schema_privilege('warehouse_diagnostics','prediction','USAGE')
                   AND NOT has_table_privilege(current_user,'prediction.model_registry','INSERT')
                   AND has_table_privilege(current_user,'prediction.dataset','INSERT')
                   AND NOT has_table_privilege(current_user,'prediction.feature_snapshot','UPDATE')
                   AND NOT has_table_privilege(current_user,'prediction.training_run','DELETE')
                """,Boolean.class)).isTrue();
    }

    @Test
    void rejectsAnonymousAndMalformedBearerRequestsAndRecordsCorrelations() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            for (String path : new String[] {"/api/v1/tenants", "/api/v1/tenants/1/companies",
                    "/api/v1/companies/1/warehouses", "/api/v1/warehouses/1/zones",
                    "/api/v1/warehouses/1/zones/1/locations", "/api/v1/iam/users", "/api/v1/audit/events"}) {
                var response = client.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(401);
                assertThat(response.headers().firstValue("WWW-Authenticate").orElseThrow()).isEqualTo("Bearer");
            }
            var invalid = client.send(request("/api/v1/tenants").header("Authorization", "Bearer not-a-jwt")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(invalid.statusCode()).isEqualTo(401);
            UUID correlation = UUID.fromString(invalid.headers().firstValue("X-Correlation-ID").orElseThrow());
            assertThat(jdbc.queryForObject("""
                    SELECT action FROM audit.security_event WHERE correlation_id = ? AND actor_id IS NULL
                    """, String.class, correlation)).isEqualTo("AUTHENTICATION_REQUIRED");
        }
    }

    @Test
    void reportsHealthyWithPostgresConfigured() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> response = client.send(request("/actuator/health").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(new JSONObject(response.body()).getString("status")).isEqualTo("UP");
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(10));
    }
}
