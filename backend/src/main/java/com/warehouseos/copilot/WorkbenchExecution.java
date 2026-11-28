package com.warehouseos.copilot;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import static com.warehouseos.inbound.OpsDatabase.v;

@Component
@Profile("local")
class WorkbenchExecution {
    private static final int MAX_BYTES=60*1024;
    private static final double MAX_COST=25_000;
    private final Semaphore capacity=new Semaphore(2);
    private final Map<UUID,Active> active=new ConcurrentHashMap<>();
    private final OpsDatabase db;
    private final ObjectMapper mapper;
    private final String url;
    private final String credential;

    record Result(List<String> columns,List<List<String>> rows,boolean truncated,long elapsedMs) {}
    static final class Rejected extends RuntimeException {
        final String code;
        Rejected(String code) {super(code);this.code=code;}
    }
    static final class Active {
        final Scope scope;
        final long actor;
        private boolean cancelled;
        private Statement statement;
        Active(Scope scope,long actor) {this.scope=scope;this.actor=actor;}
        synchronized void attach(Statement next) {
            check(); statement=next;
        }
        synchronized void detach() {statement=null;}
        synchronized void check() {if (cancelled) throw new Rejected("CANCELLED");}
        synchronized void cancel() {
            cancelled=true;
            if (statement!=null) {
                try {statement.cancel();}
                catch (SQLException ignored) { /* The server-side deadline still applies. */ }
            }
        }
    }

    WorkbenchExecution(OpsDatabase db,ObjectMapper mapper,Environment environment) {
        this.db=db;this.mapper=mapper;
        this.url=environment.getProperty("spring.datasource.url","");
        this.credential=environment.getProperty("warehouse.diagnostics.password","");
    }

    Result run(Scope scope,long actor,UUID operation,WorkbenchPlan.Bound query) {
        if (credential.isBlank()) throw new Rejected("DIAGNOSTIC_LOGIN_UNCONFIGURED");
        if (!capacity.tryAcquire()) throw new Rejected("DIAGNOSTIC_CAPACITY");
        var flow=new Active(scope,actor);
        if (active.putIfAbsent(operation,flow)!=null) {
            capacity.release();
            throw new Rejected("EXECUTION_ID_IN_USE");
        }
        var lease=UUID.randomUUID();
        var start=System.nanoTime();
        boolean issued=false;
        try (var connection=connect()) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            long pid=prepare(connection);
            flow.check();
            db.execute("DELETE FROM workbench.scope_lease WHERE expires_at<statement_timestamp()",scope,Map.of());
            db.execute("""
                    INSERT INTO workbench.scope_lease(token,backend_pid,tenant_id,warehouse_id)
                    VALUES (:token,:pid,:tenant_id,:warehouse_id)
                    """,scope,v("token",lease,"pid",pid));
            issued=true;
            bindLease(connection,lease);
            checkPlan(connection,flow,query);
            return rows(connection,flow,query,start);
        } catch (SQLException rejected) {
            flow.check();
            String code=switch (java.util.Objects.toString(rejected.getSQLState(),"")) {
                case "57014" -> "STATEMENT_TIMEOUT";
                case "55P03" -> "LOCK_TIMEOUT";
                case "42501","25006" -> "DIAGNOSTIC_ACCESS_DENIED";
                default -> "DIAGNOSTIC_QUERY_FAILED";
            };
            throw new Rejected(code);
        } finally {
            active.remove(operation,flow);
            capacity.release();
            if (issued) db.execute("DELETE FROM workbench.scope_lease WHERE token=:token",scope,v("token",lease));
        }
    }

    void cancel(Scope scope,long actor,UUID operation) {
        var running=active.get(operation);
        if (running==null || !running.scope.equals(scope) || running.actor!=actor) {
            throw new com.warehouseos.foundation.CatalogNotFound("Active diagnostic query");
        }
        running.cancel();
    }

    private Connection connect() throws SQLException {
        if (!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/warehouse_os(?:_test)?")) {
            throw new Rejected("DIAGNOSTIC_CONNECTION_NOT_LOCAL");
        }
        var options=new Properties();
        options.setProperty("user","warehouse_diagnostics");
        options.setProperty("password",credential);
        options.setProperty("connectTimeout","3");
        options.setProperty("socketTimeout","8");
        options.setProperty("cancelSignalTimeout","1");
        return DriverManager.getConnection(url,options);
    }

    private static long prepare(Connection connection) throws SQLException {
        try (var statement=connection.createStatement()) {
            statement.execute("SET LOCAL search_path = pg_catalog");
            statement.execute("SET LOCAL lock_timeout = '200ms'");
            statement.execute("SET LOCAL statement_timeout = '2500ms'");
            try (var info=statement.executeQuery("SELECT pg_catalog.pg_backend_pid()")) {
                if (!info.next()) throw new Rejected("DIAGNOSTIC_LOGIN_UNAVAILABLE");
                return info.getLong(1);
            }
        }
    }

    private static void bindLease(Connection connection,UUID lease) throws SQLException {
        try (var statement=connection.prepareStatement("SELECT pg_catalog.set_config('warehouse_diagnostics.lease', ?, true)")) {
            statement.setString(1,lease.toString());
            statement.execute();
        }
    }

    private void checkPlan(Connection connection,Active flow,WorkbenchPlan.Bound query) throws SQLException {
        try (var prep=connection.prepareStatement("EXPLAIN (FORMAT JSON) "+query.sql())) {
            bind(prep,query);
            flow.attach(prep);
            try (var result=prep.executeQuery()) {
                if (!result.next()) throw new Rejected("QUERY_PLAN_REJECTED");
                var cost=mapper.readTree(result.getString(1)).path(0).path("Plan").path("Total Cost");
                if (!cost.isNumber() || cost.asDouble()>MAX_COST) throw new Rejected("QUERY_PLAN_COST_LIMIT");
            } finally {flow.detach();}
        }
    }

    private Result rows(Connection connection,Active flow,WorkbenchPlan.Bound query,long start) throws SQLException {
        var values=new ArrayList<List<String>>();
        int bytes=0;
        boolean truncated=false;
        try (var prep=connection.prepareStatement(query.sql())) {
            prep.setMaxRows(query.limit());
            bind(prep,query);
            flow.attach(prep);
            try (var result=prep.executeQuery()) {
                while (result.next()) {
                    flow.check();
                    var row=new ArrayList<String>();
                    for (int index=1;index<=query.columns().size();index++) {
                        String value=result.getString(index);
                        row.add(value==null?null:CopilotRedaction.text(value,500));
                    }
                    bytes+=mapper.writeValueAsString(row).getBytes(StandardCharsets.UTF_8).length+1;
                    if (bytes>MAX_BYTES) {
                        truncated=true;
                        break;
                    }
                    values.add(row);
                }
            } finally {flow.detach();}
        }
        flow.check();
        return new Result(query.columns(),values,truncated,java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start));
    }

    private static void bind(PreparedStatement prep,WorkbenchPlan.Bound query) throws SQLException {
        for (int index=0;index<query.values().size();index++) prep.setObject(index+1,query.values().get(index));
    }
}
