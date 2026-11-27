package com.warehouseos.execution;

import java.util.List;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.InventoryPlacement;
import com.warehouseos.inventory.InventoryLedger;
import com.warehouseos.inventory.InventoryReservations;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.execution.ExecutionData.*;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class ReplenishmentExecution {
    private static final String REQUEST = "replenishment.request";
    private final ExecutionData data;
    private final ExecutionTasks tasks;
    private final InventoryPlacement placements;
    private final InventoryLedger ledger;
    private final InventoryReservations reservations;

    record Plan(@NotNull @Positive Long pickTaskId, @NotNull @Positive Long destinationLocationId) {}
    record Scan(@NotBlank @Size(max=80) String sourceLocation, @NotBlank @Size(max=80) String sourceLpn,
                @NotBlank @Size(max=80) String destination, @NotBlank @Size(max=80) String destinationLpn,
                @Size(max=1000) List<@NotBlank @Size(max=80) String> serials) {}
    record Reason(@NotBlank @Size(max=500) String reason) {}

    ReplenishmentExecution(ExecutionData data, ExecutionTasks tasks, InventoryPlacement placements,
            InventoryLedger ledger, InventoryReservations reservations) {
        this.data = data;
        this.tasks = tasks;
        this.placements = placements;
        this.ledger = ledger;
        this.reservations = reservations;
    }

    @Transactional
    public JsonNode plan(long tenant, long warehouse, String pickVersion, String key, Plan input) {
        var scope = data.lock(tenant, warehouse, REPLENISH);
        return data.db.replay(scope, "REPLENISH_PLAN", key, input, () -> {
            var pick = tasks.task(scope, input.pickTaskId(), pickVersion);
            if (!"PICK".equals(pick.get("task_type")) || !"READY".equals(pick.get("status"))) {
                throw conflict("Replenishment must be linked to an unclaimed pick.");
            }
            var allocation = data.db.one("""
                    SELECT a.* FROM wave.pick_detail p JOIN wave.allocation_result a ON a.id=p.allocation_id
                    JOIN wave.wave_header w ON w.id=a.wave_id
                    WHERE p.tenant_id=:tenant_id AND p.warehouse_id=:warehouse_id AND p.task_id=:task AND a.active AND w.status='RELEASED'
                    """, scope, v("task", input.pickTaskId()), "Released pick allocation");
            long reservation = number(allocation, "reservation_id");
            var source = reservations.waveStock(scope, reservation, REPLENISH);
            long destination = input.destinationLocationId();
            if (isFace(scope, number(source, "location_id"))) throw conflict("The committed stock is already at a pick face.");
            var quantity = decimal(data.db.find("inventory.reservation", scope, reservation), "remaining_quantity");
            var capacity = destination(scope, source, destination, quantity, null);
            var task = data.db.insert(TASK, scope, v("task_type", "REPLENISH", "status", "READY",
                    "priority", pick.get("priority"), "actor_id", data.db.actor()));
            var request = data.add(REQUEST, scope, v("wave_id", allocation.get("wave_id"), "allocation_id", allocation.get("id"),
                    "reservation_id", reservation, "pick_task_id", pick.get("id"), "task_id", task.get("id"),
                    "source_balance_id", source.get("id"), "source_location_id", source.get("location_id"),
                    "destination_location_id", destination, "quantity", quantity,
                    "reserved_weight_g", capacity.weight(), "reserved_volume_mm3", capacity.volume()));
            var dependency = data.add("task.execution_dependency", scope, v("task_id", pick.get("id"), "prerequisite_id", task.get("id")));
            data.db.audit("CREATE", "work_task", scope, null, task);
            data.db.audit("CREATE", "replenishment_request", scope, null, request);
            data.db.audit("CREATE", "task_dependency", scope, null, dependency);
            data.transition(scope, pick, "AWAIT_REPLENISHMENT", v("status", "BLOCKED"));
            data.event(scope, "replenishment.task.created", "replenishment", request);
            return request;
        });
    }

    @Transactional
    public JsonNode confirm(long tenant, long warehouse, long requestId, String version, String key, Scan scan) {
        var scope = data.lock(tenant, warehouse, REPLENISH);
        return data.db.replay(scope, "REPLENISH_CONFIRM", key, v("id", requestId, "scan", scan), () -> {
            var request = open(scope, requestId, version);
            var task = data.db.find(TASK, scope, number(request, "task_id"));
            tasks.owner(scope, task);
            if (!"IN_PROGRESS".equals(task.get("status"))) throw conflict("Start the assigned replenishment task first.");
            var pick = data.db.find(TASK, scope, number(request, "pick_task_id"));
            if (!"BLOCKED".equals(pick.get("status"))) throw conflict("The dependent pick no longer waits for replenishment.");
            long reservation = number(request, "reservation_id"), destination = number(request, "destination_location_id");
            var source = reservations.waveStock(scope, reservation, REPLENISH);
            var location = data.db.one("SELECT * FROM facility.location_master WHERE warehouse_id=:warehouse_id AND id=:id",
                    scope, v("id", destination), "Pick face");
            if (number(source, "id") != number(request, "source_balance_id")
                    || !code(scan.sourceLocation()).equals(source.get("location_code"))
                    || !code(scan.sourceLpn()).equals(source.get("lpn_code")) || !code(scan.destination()).equals(location.get("code"))) {
                throw invalid("Scan the committed reserve location, source LPN and assigned pick face.");
            }
            var quantity = decimal(request, "quantity");
            if (quantity.compareTo(decimal(data.db.find("inventory.reservation", scope, reservation), "remaining_quantity")) != 0) {
                throw conflict("The committed quantity changed before the movement.");
            }
            destination(scope, source, destination, quantity, requestId);
            var moved = reservations.replenishWave(scope, reservation, destination, scan.destinationLpn(), scan.serials(), requestId);
            var evidence = data.add("replenishment.confirmation", scope, v("request_id", requestId,
                    "destination_balance_id", moved.get("id"), "quantity", quantity));
            data.db.audit("CONFIRM", "replenishment_confirmation", scope, null, evidence);
            var after = data.db.revise(REQUEST, scope, request, v("status", "COMPLETED"));
            data.db.audit("COMPLETE", "replenishment_request", scope, request, after);
            data.transition(scope, task, "COMPLETE", v("status", "COMPLETED"));
            tasks.requireDependencies(scope, number(pick, "id"));
            data.transition(scope, pick, "REPLENISHED", v("status", "READY"));
            data.event(scope, "replenishment.completed", "replenishment", after);
            return after;
        });
    }

    @Transactional
    public JsonNode cancel(long tenant, long warehouse, long requestId, String version, String key, Reason reason) {
        var scope = data.lock(tenant, warehouse, RESOLVE);
        return data.db.replay(scope, "REPLENISH_CANCEL", key, v("id", requestId, "reason", reason), () -> {
            var request = open(scope, requestId, version);
            var task = data.db.find(TASK, scope, number(request, "task_id"));
            if (!List.of("READY", "ASSIGNED", "EXCEPTION").contains(task.get("status"))) {
                throw conflict("Unstarted or exception work can be cancelled after verifying stock at the source.");
            }
            var pick = data.db.find(TASK, scope, number(request, "pick_task_id"));
            if (!"BLOCKED".equals(pick.get("status"))) throw conflict("The dependent pick already changed.");
            var dependency = data.db.one("""
                    UPDATE task.execution_dependency SET cancelled_at=clock_timestamp()
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND task_id=:task AND prerequisite_id=:previous
                      AND cancelled_at IS NULL RETURNING *
                    """, scope, v("task", pick.get("id"), "previous", task.get("id")), "Active dependency");
            var evidence = data.add("task.execution_exception", scope, v("task_id", task.get("id"),
                    "code", "REPLENISHMENT_CANCELLED", "description", reason.reason().strip()));
            data.db.audit("CANCEL", "task_dependency", scope, null, dependency);
            data.db.audit("REPORT", "execution_exception", scope, null, evidence);
            var after = data.db.revise(REQUEST, scope, request, v("status", "CANCELLED"));
            data.db.audit("CANCEL", "replenishment_request", scope, request, after);
            data.transition(scope, task, "CANCEL", v("status", "CANCELLED"));
            data.transition(scope, pick, "RESTORE_SOURCE", v("status", "READY"));
            return after;
        });
    }

    private Map<String, Object> open(Scope scope, long id, String version) {
        var request = data.db.find(REQUEST, scope, id);
        match(version, number(request, "version"));
        if (!"PLANNED".equals(request.get("status"))) throw conflict("The replenishment is no longer open.");
        return request;
    }

    private InventoryPlacement.Slot destination(Scope scope, Map<String,Object> source, long destination,
            java.math.BigDecimal quantity, Long ignore) {
        if (number(source, "location_id") == destination || !isFace(scope, destination)) {
            throw invalid("Choose another storage location configured as a pick face.");
        }
        ledger.unlocked(scope, destination, null);
        var item = ledger.requireActiveItem(scope, number(source, "item_id"));
        return placements.require(scope, source, item, destination, quantity, null, ignore);
    }

    private boolean isFace(Scope scope, long id) {
        var location = data.db.optional("""
                SELECT pick_face FROM wave.pick_location WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND location_id=:id ORDER BY revision DESC LIMIT 1
                """, scope, v("id", id));
        return location != null && Boolean.TRUE.equals(location.get("pick_face"));
    }
}
