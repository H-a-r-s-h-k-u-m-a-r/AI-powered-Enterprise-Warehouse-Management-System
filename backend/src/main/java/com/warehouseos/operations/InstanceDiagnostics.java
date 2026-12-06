package com.warehouseos.operations;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import com.warehouseos.audit.CorrelationFilter;
import com.warehouseos.iam.Scope;
import com.warehouseos.iam.SessionAccess;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("local")
class InstanceDiagnostics {
    private static final String SUMMARY = """
            WITH sessions AS (
                SELECT count(*) FILTER (WHERE state IN ('active','idle in transaction')
                    AND xact_start < statement_timestamp()-interval '60 seconds') AS long_visible_transactions,
                    count(*) FILTER (WHERE wait_event_type='Lock') AS visible_lock_waits
                FROM pg_catalog.pg_stat_activity
                WHERE datname=current_database() AND pid<>pg_backend_pid()
            ), indexes AS (
                SELECT count(*) FILTER (WHERE NOT i.indisvalid OR NOT i.indisready) AS catalog_invalid_indexes
                FROM pg_catalog.pg_index i JOIN pg_catalog.pg_class c ON c.oid=i.indrelid
                JOIN pg_catalog.pg_namespace n ON n.oid=c.relnamespace
                WHERE n.nspname IN ('inventory','outbound','wave','task','shipping','scheduler','integration','automation','event')
            ), statistics AS (
                SELECT coalesce(sum(seq_scan),0) AS sequential_scans, coalesce(sum(idx_scan),0) AS index_scans,
                       coalesce(sum(n_live_tup),0) AS estimated_live_tuples
                FROM pg_catalog.pg_stat_user_tables
            )
            SELECT sessions.*, indexes.*, statistics.*,
                   pg_is_in_recovery() AS replica_recovery
            FROM sessions CROSS JOIN indexes CROSS JOIN statistics
            """;

    private final JdbcTemplate jdbc;
    private final SessionAccess access;
    private final MeterRegistry meters;

    private static final String OPERATIONS = """
            WITH scheduler_sample AS (
                SELECT status, extract(epoch FROM finished_at-started_at)*1000 AS ms
                FROM scheduler.job_attempt ORDER BY id DESC LIMIT 256
            ), delivery_sample AS (
                SELECT status, extract(epoch FROM finished_at-started_at)*1000 AS ms
                FROM event.delivery_attempt ORDER BY id DESC LIMIT 256
            ), automation_sample AS (
                SELECT status FROM automation.command ORDER BY id DESC LIMIT 256
            ), request_sample AS (
                SELECT error_code FROM ai.request_context ORDER BY id DESC LIMIT 256
            ), assessment_sample AS (
                SELECT model_latency_ms FROM support.assessment ORDER BY id DESC LIMIT 256
            ), workbench_sample AS (
                SELECT status, duration_ms FROM workbench.query_history ORDER BY id DESC LIMIT 256
            ), prediction_sample AS (
                SELECT outcome, latency_ms FROM prediction.serving_observation ORDER BY id DESC LIMIT 256
            )
            SELECT 'SCHEDULER_ATTEMPTS' AS signal, count(*) AS sampled,
                   count(*) FILTER (WHERE status IN ('FAILED','STALE','TIMED_OUT')) AS flagged, avg(ms) AS mean_ms
                FROM scheduler_sample
            UNION ALL SELECT 'DELIVERY_ATTEMPTS', count(*), count(*) FILTER (WHERE status IN ('FAILED','STALE')), avg(ms)
                FROM delivery_sample
            UNION ALL SELECT 'AUTOMATION_COMMANDS', count(*),
                count(*) FILTER (WHERE status IN ('FAILED','OUTCOME_UNKNOWN','TIMED_OUT')), NULL FROM automation_sample
            UNION ALL SELECT 'COPILOT_PROVIDER_FAILURES', count(*),
                count(*) FILTER (WHERE left(error_code,9)='PROVIDER_'), NULL FROM request_sample
            UNION ALL SELECT 'SUPPORT_PROVIDER_LATENCY', count(model_latency_ms), NULL, avg(model_latency_ms) FROM assessment_sample
            UNION ALL SELECT 'WORKBENCH_TIMEOUTS', count(*),
                count(*) FILTER (WHERE status IN ('STATEMENT_TIMEOUT','ENGINE_TIMEOUT','LOCK_TIMEOUT')), avg(duration_ms)
                FROM workbench_sample
            UNION ALL SELECT 'PREDICTION_AVAILABILITY', count(*),
                count(*) FILTER (WHERE outcome IN ('ENGINE_UNAVAILABLE','FALLBACK','INSUFFICIENT_DATA')), avg(latency_ms)
                FROM prediction_sample
            """;

    InstanceDiagnostics(JdbcTemplate jdbc, SessionAccess access, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.access = access;
        this.meters = meters;
    }

    @GetMapping("/api/v1/operations/instance")
    public Map<String,Object> read(@RequestAttribute(CorrelationFilter.HEADER) UUID correlation) {
        access.require("operations.instance.read", Scope.global());
        var result = new LinkedHashMap<String,Object>();
        result.put("observed_at", Instant.now());
        result.put("correlation_id", correlation);
        result.put("database", sample(SUMMARY));
        result.put("database_size", sample("SELECT pg_database_size(current_database()) AS database_bytes"));
        result.put("recent_operations", readSamples(OPERATIONS));
        result.put("transaction_age_threshold_seconds", 60);
        result.put("activity_visibility", "RUNTIME_DATABASE_ROLE");
        result.put("index_check", "CATALOG_VALIDITY");
        result.put("migration_access", "OWNER_CHECK_REQUIRED");
        result.put("connection_pool", pool());
        result.put("http", http());
        return result;
    }

    @GetMapping("/api/v1/operations/instance/summary")
    public Map<String,Object> summary(@RequestAttribute(CorrelationFilter.HEADER) UUID correlation) {
        access.require("operations.instance.read", Scope.global());
        var result = new LinkedHashMap<String,Object>();
        result.put("observed_at", Instant.now());
        result.put("correlation_id", correlation);
        var database = sample(SUMMARY);
        result.put("database_status", database.getOrDefault("status", "SAMPLED"));
        for (var name : List.of("long_visible_transactions", "visible_lock_waits", "catalog_invalid_indexes",
                "replica_recovery")) {
            if (database.containsKey(name)) result.put(name, database.get(name));
        }
        result.put("activity_visibility", "RUNTIME_DATABASE_ROLE");
        result.put("index_check", "CATALOG_VALIDITY");
        var pool = pool();
        result.put("pool_active", pool.get("active"));
        result.put("pool_pending", pool.get("pending"));
        result.put("pool_max", pool.get("max"));
        var requests = http();
        result.put("http_requests", requests.get("requests"));
        result.put("http_errors", requests.get("errors"));
        result.put("http_mean_ms", requests.get("mean_ms"));
        return result;
    }

    private Map<String,Object> pool() {
        return Map.of("active", gauge("hikaricp.connections.active"),
                "idle", gauge("hikaricp.connections.idle"), "pending", gauge("hikaricp.connections.pending"),
                "max", gauge("hikaricp.connections.max"));
    }

    private Map<String,Object> http() {
        var requests = meters.find("http.server.requests").timers();
        var errors = meters.find("http.server.requests").timers().stream().filter(InstanceDiagnostics::error).toList();
        long count = requests.stream().mapToLong(Timer::count).sum();
        double total = requests.stream().mapToDouble(timer -> timer.totalTime(TimeUnit.MILLISECONDS)).sum();
        return Map.of("requests", count, "errors", errors.stream().mapToLong(Timer::count).sum(),
                "mean_ms", count == 0 ? 0 : total / count,
                "max_ms", requests.stream().mapToDouble(timer -> timer.max(TimeUnit.MILLISECONDS)).max().orElse(0));
    }

    private Map<String,Object> sample(String query) {
        return readSamples(query).getFirst();
    }

    private List<Map<String,Object>> readSamples(String query) {
        try {
            return jdbc.query(connection -> {
                var statement = connection.prepareStatement(query);
                statement.setQueryTimeout(3);
                return statement;
            }, new ColumnMapRowMapper());
        } catch (QueryTimeoutException timeout) {
            return List.of(Map.of("status", "TIMED_OUT"));
        }
    }

    private static boolean error(Timer timer) {
        String status = timer.getId().getTag("status");
        return status != null && (status.startsWith("4") || status.startsWith("5"));
    }

    private Object gauge(String name) {
        var gauges = meters.find(name).gauges();
        if (gauges.isEmpty()) return "UNAVAILABLE";
        double count = gauges.stream().mapToDouble(gauge -> gauge.value()).sum();
        return Double.isFinite(count) ? (long) count : "UNAVAILABLE";
    }
}
