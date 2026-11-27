package com.warehouseos.execution;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import static com.warehouseos.execution.ExecutionData.*;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class ExecutionTasks {
    private static final List<String> RUNNABLE = List.of("READY", "ASSIGNED", "IN_PROGRESS");
    private final ExecutionData data;

    record Assignment(@NotNull @Positive Long workerId, @Min(1) @Max(999) Integer priority) {}
    record Group(@NotBlank @Size(max=80) String code, @NotNull @Positive Long waveId,
                 @NotBlank @Pattern(regexp="LIST|BATCH|ZONE") String kind, @Positive Long zoneId,
                 @NotEmpty @Size(max=250) List<@NotNull @Positive Long> taskIds) {}
    record Incident(@NotBlank @Size(max=40) String code, @NotBlank @Size(max=500) String description) {}

    ExecutionTasks(ExecutionData data) {
        this.data = data;
    }

    @Transactional
    public Map<String, Object> assign(long tenant, long warehouse, long id, String version, Assignment input) {
        var scope = data.lock(tenant, warehouse, ASSIGN);
        var task = task(scope, id, version);
        if (!List.of("READY", "ASSIGNED").contains(task.get("status"))) {
            throw conflict("Only available or unstarted work can be assigned.");
        }
        verifyWorker(scope, (String) task.get("task_type"), input.workerId());
        return assigned(scope, task, input.workerId(), input.priority());
    }

    @Transactional
    public Map<String, Object> act(long tenant, long warehouse, long id, String version, String action) {
        var scope = data.lock(tenant, warehouse, permissionForAction(action));
        var task = task(scope, id, version);
        if (List.of("claim", "start").contains(action)) requireExecution(scope, task);
        Object status = task.get("status");
        return present(switch (action) {
            case "claim" -> {
                if (!"READY".equals(status) || task.get("assigned_actor_id") != null) throw conflict("The task is already assigned or unavailable.");
                verifyWorker(scope, (String) task.get("task_type"), data.db.actor());
                yield assigned(scope, task, data.db.actor(), null);
            }
            case "start" -> {
                if (!"ASSIGNED".equals(status)) throw conflict("Claim or assign the task before starting.");
                owner(scope, task);
                requireDependencies(scope, id);
                var after = data.transition(scope, task, "START", v("status", "IN_PROGRESS"));
                data.event(scope, "task.started", "work_task", after);
                yield after;
            }
            case "hold" -> {
                if (!RUNNABLE.contains(status)) throw conflict("This task is unavailable for hold.");
                yield data.transition(scope, task, "HOLD", v("status", "HELD", "hold_from", status));
            }
            case "resume" -> {
                if (!"HELD".equals(status)) throw conflict("This task is not held.");
                requireDependencies(scope, id);
                yield data.transition(scope, task, "RESUME", v("status", task.get("hold_from"), "hold_from", null));
            }
            default -> throw invalid("Unknown task operation.");
        });
    }

    @Transactional
    public Map<String, Object> exception(long tenant, long warehouse, long id, String version, Incident input) {
        var scope = data.lock(tenant, warehouse, READ);
        var task = task(scope, id, version);
        requireExecution(scope, task);
        owner(scope, task);
        if (!"IN_PROGRESS".equals(task.get("status"))) throw conflict("Start the assigned task before reporting an exception.");
        String reason = code(input.code());
        var evidence = data.add("task.execution_exception", scope, v("task_id", id, "code", reason,
                "description", input.description().strip()));
        data.db.audit("REPORT", "execution_exception", scope, null, evidence);
        return present(data.transition(scope, task, "EXCEPTION", v("status", "EXCEPTION")));
    }

    @Transactional
    public Map<String, Object> group(long tenant, long warehouse, Group input) {
        var scope = data.lock(tenant, warehouse, ASSIGN);
        data.db.find("wave.wave_header", scope, input.waveId());
        if ("ZONE".equals(input.kind()) != (input.zoneId() != null)) throw invalid("Supply a zone only for a zone group.");
        if (new HashSet<>(input.taskIds()).size() != input.taskIds().size()) throw invalid("Select each task once.");
        long matching = data.db.count("""
                SELECT count(*) FROM wave.pick_detail p JOIN task.work_task t ON t.id=p.task_id
                JOIN wave.allocation_result a ON a.id=p.allocation_id AND a.active
                JOIN inventory.reservation r ON r.id=a.reservation_id
                JOIN inventory.inventory_balance b ON b.id=r.balance_id
                JOIN facility.location_master l ON l.id=b.location_id
                WHERE p.tenant_id=:tenant_id AND p.warehouse_id=:warehouse_id AND p.wave_id=:wave
                  AND p.task_id IN (:tasks) AND t.status IN ('READY','ASSIGNED','BLOCKED')
                  AND (CAST(:zone AS bigint) IS NULL OR l.zone_id=:zone)
                """, scope, v("wave", input.waveId(), "tasks", input.taskIds(), "zone", input.zoneId()));
        if (matching != input.taskIds().size()) throw conflict("Select unstarted picks from the same wave and configured zone.");
        var group = data.add("task.work_group", scope, v("wave_id", input.waveId(), "code", code(input.code()),
                "kind", input.kind(), "zone_id", input.zoneId()));
        int position = 0;
        for (long id : input.taskIds()) {
            var member = data.add("task.work_group_member", scope, v("group_id", group.get("id"), "task_id", id, "position", ++position));
            data.db.audit("ADD", "task_group_member", scope, null, member);
        }
        data.db.audit("CREATE", "task_group", scope, null, group);
        return present(group);
    }

    void requireGroup(Scope scope, Long group, long task, long location) {
        if (group == null) return;
        if (data.db.count("""
                SELECT count(*) FROM task.work_group_member m JOIN task.work_group g ON g.id=m.group_id
                JOIN facility.location_master l ON l.warehouse_id=m.warehouse_id AND l.id=:location
                WHERE m.tenant_id=:tenant_id AND m.warehouse_id=:warehouse_id AND m.group_id=:group AND m.task_id=:task
                  AND (g.kind<>'ZONE' OR g.zone_id=l.zone_id)
                """, scope, v("group", group, "task", task, "location", location))!=1) {
            throw conflict("The current pick does not belong to this work group or zone.");
        }
    }

    Map<String, Object> task(Scope scope, long id, String version) {
        var task = data.db.find(TASK, scope, id);
        if (!List.of("PICK", "REPLENISH").contains(task.get("task_type"))) {
            throw conflict("Use the inbound workspace for putaway tasks.");
        }
        match(version, number(task, "version"));
        return task;
    }

    void owner(Scope scope, Map<String, Object> task) {
        if (task.get("assigned_actor_id") == null || number(task, "assigned_actor_id") != data.db.actor()) {
            throw new AccessDeniedException("Only the assigned warehouse worker may execute this task.");
        }
        verifyWorker(scope, (String) task.get("task_type"), data.db.actor());
    }

    void requireDependencies(Scope scope, long task) {
        if (data.db.count("""
                SELECT count(*) FROM task.execution_dependency d JOIN task.work_task p ON p.id=d.prerequisite_id
                WHERE d.tenant_id=:tenant_id AND d.warehouse_id=:warehouse_id AND d.task_id=:task
                  AND d.cancelled_at IS NULL AND p.status<>'COMPLETED'
                """, scope, v("task", task)) > 0) throw conflict("A prerequisite task has not completed.");
    }

    private void requireExecution(Scope scope, Map<String, Object> task) {
        if (!data.db.can(scope, executionPermission((String) task.get("task_type")))) {
            throw new AccessDeniedException("This task requires its warehouse execution permission.");
        }
    }

    private void verifyWorker(Scope scope, String type, long worker) {
        if (data.db.count("""
                SELECT count(*) FROM iam.user_profile u WHERE u.id=:worker AND u.kind='PERSON' AND u.enabled
                  AND EXISTS (SELECT 1 FROM iam.user_role r JOIN iam.role_permission rp ON rp.role_id=r.role_id
                      JOIN iam.permission_master p ON p.id=rp.permission_id
                      WHERE r.user_id=u.id AND p.code=:permission
                        AND (r.scope='GLOBAL' OR (r.tenant_id=:tenant_id AND (r.warehouse_id IS NULL OR r.warehouse_id=:warehouse_id))))
                """, scope, v("worker", worker, "permission", executionPermission(type))) != 1) {
            throw invalid("Choose an enabled worker with execution permission in this warehouse.");
        }
    }

    private Map<String, Object> assigned(Scope scope, Map<String, Object> task, long actor, Integer priority) {
        var next = data.transition(scope, task, "ASSIGN", v("status", "ASSIGNED", "assigned_actor_id", actor,
                "priority", priority == null ? task.get("priority") : priority));
        data.event(scope, "task.assigned", "work_task", next);
        return present(next);
    }

    private static String executionPermission(String type) {
        return "PICK".equals(type) ? PICK : REPLENISH;
    }

    private static String permissionForAction(String action) {
        return List.of("hold", "resume").contains(action) ? ASSIGN : READ;
    }
}
