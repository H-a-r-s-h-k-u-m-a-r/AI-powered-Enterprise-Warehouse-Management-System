package com.warehouseos.execution;

import java.util.Locale;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import static com.warehouseos.inbound.OpsDatabase.*;

@Component
@Profile("local")
class ExecutionData {
    static final String ROOT = "/api/v1/execution/tenants/{tenant}/warehouses/{warehouse}";
    static final String READ = "execution.read";
    static final String ASSIGN = "execution.assign";
    static final String REPLENISH = "execution.replenish";
    static final String PICK = "execution.pick";
    static final String RESOLVE = "execution.resolve";
    static final String PACK = "execution.pack";
    static final String REOPEN = "execution.reopen";
    static final String REPRINT = "execution.reprint";
    static final String STAGE = "execution.stage";
    static final String CONFIGURE = "execution.configure";
    static final String DIAGNOSTICS = "execution.diagnostics";
    static final String TASK = "task.work_task";
    final OpsDatabase db;

    ExecutionData(OpsDatabase db) {
        this.db = db;
    }

    Scope lock(long tenant, long warehouse, String permission) {
        var scope = db.scope(tenant, warehouse, permission);
        db.lock(scope);
        return scope;
    }

    Map<String, Object> add(String table, Scope scope, Map<String, Object> fields) {
        fields.put("actor_id", db.actor());
        fields.put("correlation_id", db.correlation());
        return db.insert(table, scope, fields);
    }

    Map<String, Object> transition(Scope scope, Map<String, Object> before, String action, Map<String, ?> fields) {
        var after = db.revise(TASK, scope, before, fields);
        db.insert("task.task_status_history", scope, v("task_id", after.get("id"), "status", after.get("status"),
                "previous_status", before.get("status"), "action", action, "actor_id", db.actor(),
                "correlation_id", db.correlation()));
        db.audit(action, "work_task", scope, before, after);
        return after;
    }

    void event(Scope scope, String type, String aggregate, Map<String, Object> subject) {
        var payload = present(subject);
        payload.put("schema_version", 1);
        db.event(type, aggregate, scope, number(subject, "id"), payload);
    }

    static String code(String value) {
        if (value == null || !value.strip().matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,79}")) {
            throw invalid("Supply a valid warehouse operation code.");
        }
        return value.strip().toUpperCase(Locale.ROOT);
    }
}
