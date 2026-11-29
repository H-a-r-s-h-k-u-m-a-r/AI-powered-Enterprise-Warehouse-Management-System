package com.warehouseos.execution;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import com.warehouseos.inventory.InventoryReservations;
import tools.jackson.databind.JsonNode;

import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
public class AutomationPickExecution {
    public record Scans(@NotBlank @Size(max=80) String sourceLocation, @NotBlank @Size(max=80) String sourceLpn,
                        @NotBlank @Size(max=80) String item, @Size(max=80) String lot,
                        @NotBlank @Size(max=80) String tote,
                        @Size(max=1000) List<@NotBlank @Size(max=80) String> serials, @Positive Long groupId) {}

    private final OpsDatabase db;
    private final InventoryReservations reservations;
    private final PickExecution picks;
    private final ShortPickExecution shorts;
    private final ExecutionTasks tasks;

    AutomationPickExecution(OpsDatabase db, InventoryReservations reservations, PickExecution picks,
            ShortPickExecution shorts, ExecutionTasks tasks) {
        this.db = db;
        this.reservations = reservations;
        this.picks = picks;
        this.shorts = shorts;
        this.tasks = tasks;
    }

    public Map<String,Object> assignment(Scope scope, long taskId, String version, long mappedLocation) {
        db.scope(scope.tenantId(), scope.warehouseId(), ExecutionData.PICK);
        var task = tasks.task(scope, taskId, version);
        if (!"PICK".equals(task.get("task_type")) || !"IN_PROGRESS".equals(task.get("status"))) {
            throw conflict("Start the assigned pick before activating a station.");
        }
        tasks.owner(scope, task);
        tasks.requireDependencies(scope, taskId);
        var allocation = picks.allocation(scope, taskId);
        long reservationId = number(allocation, "reservation_id");
        var source = reservations.waveStock(scope, reservationId, ExecutionData.PICK);
        if (number(source, "location_id") != mappedLocation) throw invalid("The station does not match the committed source location.");
        var reservation = db.find("inventory.reservation", scope, reservationId);
        return v("version", task.get("version"), "quantity", reservation.get("remaining_quantity"));
    }

    public JsonNode confirm(Scope scope, long task, long version, long evidence, BigDecimal quantity, Scans input) {
        return picks.confirm(scope.tenantId(), scope.warehouseId(), task, "\"" + version + "\"", "automation-" + evidence,
                new PickExecution.Scan(input.sourceLocation(), input.sourceLpn(), input.item(), input.lot(), input.tote(),
                        quantity, input.serials(), input.groupId()));
    }

    public JsonNode shortPick(Scope scope, long task, long version, long evidence) {
        return shorts.report(scope.tenantId(), scope.warehouseId(), task, "\"" + version + "\"", "automation-" + evidence,
                new ShortPickExecution.Report("INSUFFICIENT", "Short pick reported at the assigned WarehouseOS simulator station."));
    }
}
