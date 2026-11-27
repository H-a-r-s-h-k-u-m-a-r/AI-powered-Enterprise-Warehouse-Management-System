package com.warehouseos.execution;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inventory.InventoryReservations;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.execution.ExecutionData.*;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class ShortPickExecution {
    static final String SHORT = "picking.short_pick";
    static final String RESOLUTION = "picking.short_pick_resolution";
    private final ExecutionData data;
    private final ExecutionTasks tasks;
    private final PickExecution picking;
    private final InventoryReservations reservations;
    private final ReplenishmentExecution replenishment;

    record Report(@NotBlank @Pattern(regexp="MISSING_STOCK|DAMAGED|WRONG_LOCATION|INVALID_LPN|INSUFFICIENT|BARCODE_MISMATCH|LOT_SERIAL_MISMATCH")
                  String reason, @NotBlank @Size(max=500) String description) {}
    record Resolution(@NotBlank @Pattern(regexp="RETRY|RECOUNT|REALLOCATE|REPLENISH|BACKORDER") String action,
                      @NotBlank @Size(max=500) String notes, @Positive Long referenceId,
                      @Positive Long backorderReasonId, @Positive Long holdReasonId) {}

    ShortPickExecution(ExecutionData data, ExecutionTasks tasks, PickExecution picking,
            InventoryReservations reservations, ReplenishmentExecution replenishment) {
        this.data = data;
        this.tasks = tasks;
        this.picking = picking;
        this.reservations = reservations;
        this.replenishment = replenishment;
    }

    @Transactional
    public JsonNode report(long tenant, long warehouse, long id, String version, String key, Report input) {
        var scope = data.lock(tenant, warehouse, PICK);
        return data.db.replay(scope, "PICK_SHORT", key, v("task", id, "report", input), () -> {
            var task = tasks.task(scope, id, version);
            if (!"PICK".equals(task.get("task_type")) || !"IN_PROGRESS".equals(task.get("status"))) {
                throw conflict("Start the assigned pick before reporting a discrepancy.");
            }
            tasks.owner(scope, task);
            var allocation = picking.allocation(scope, id);
            var reservation = data.db.find("inventory.reservation", scope, number(allocation, "reservation_id"));
            if (!"ACTIVE".equals(reservation.get("status"))) throw conflict("This allocation has no outstanding pick.");
            var ticket = data.add(SHORT, scope, v("wave_id", allocation.get("wave_id"), "allocation_id", allocation.get("id"), "task_id", id,
                    "source_balance_id", reservation.get("balance_id"), "quantity", reservation.get("remaining_quantity"),
                    "reason", input.reason(), "description", input.description().strip()));
            data.db.audit("REPORT", "short_pick", scope, null, ticket);
            data.transition(scope, task, "SHORT_PICK", v("status", "EXCEPTION"));
            data.event(scope, "pick.shortage.detected", "short_pick", ticket);
            return ticket;
        });
    }

    @Transactional
    public JsonNode resolve(long tenant, long warehouse, long id, String version, String key, Resolution input) {
        var scope = data.lock(tenant, warehouse, RESOLVE);
        return data.db.replay(scope, "PICK_SHORT_RESOLVE", key, v("id", id, "resolution", input), () -> {
            var ticket = data.db.find(SHORT, scope, id);
            match(version, number(ticket, "version"));
            long taskId = number(ticket, "task_id");
            var task = data.db.find(TASK, scope, taskId);
            if (!"OPEN".equals(ticket.get("status")) || !"EXCEPTION".equals(task.get("status"))) {
                throw conflict("The short pick is no longer open.");
            }
            var allocation = picking.allocation(scope, taskId);
            long reservationId = number(allocation, "reservation_id");
            var reservation = data.db.find("inventory.reservation", scope, reservationId);
            if (!"ACTIVE".equals(reservation.get("status")) || decimal(ticket, "quantity").compareTo(decimal(reservation, "remaining_quantity"))!=0) {
                throw conflict("The reservation remainder changed after the discrepancy was filed.");
            }
            var fields = v("short_pick_id", id, "action", input.action(), "notes", input.notes().strip());
            switch (input.action()) {
                case "RECOUNT" -> fields.put("count_plan_id", recount(scope, ticket, allocation, input.referenceId()));
                case "RETRY" -> {
                    reservations.waveStock(scope, reservationId, RESOLVE);
                    restore(scope, task);
                }
                case "REALLOCATE" -> {
                    long replacement = reference(input);
                    if ("PALLET".equals(allocation.get("picking_method"))) {
                        var target = data.db.find("inventory.position", scope, replacement);
                        var lpn = data.db.find("inventory.inventory_lpn", scope, number(target, "lpn_id"));
                        if (!"PALLET".equals(lpn.get("kind")) || decimal(target, "quantity").compareTo(decimal(ticket, "quantity"))!=0) {
                            throw conflict("The replacement must cover the committed whole pallet.");
                        }
                    }
                    reservations.reallocateWave(scope, reservationId, replacement);
                    reservations.protectSuspectStock(scope, number(ticket, "source_balance_id"), decimal(ticket, "quantity"), input.holdReasonId(), input.notes());
                    fields.put("replacement_balance_id", replacement);
                    restore(scope, task);
                }
                case "REPLENISH" -> {
                    long destination = reference(input);
                    var restored = restore(scope, task);
                    var plan = replenishment.plan(tenant, warehouse, "\"" + number(restored, "version") + "\"", "short-" + id,
                            new ReplenishmentExecution.Plan(taskId, destination));
                    fields.put("replenishment_id", plan.get("id").asLong());
                }
                case "BACKORDER" -> fields.put("backorder_id", backorder(scope, ticket, allocation, input));
                default -> throw invalid("Choose a supported short-pick disposition.");
            }
            var evidence = data.add(RESOLUTION, scope, fields);
            data.db.audit("RESOLVE", "short_pick_resolution", scope, null, evidence);
            if ("BACKORDER".equals(input.action())) {
                var previous = picking.fulfillment(scope, number(allocation, "line_id"));
                long updated = data.db.count("SELECT picking.apply_backorder(:tenant_id,:warehouse_id,:id)",
                        scope, v("id", evidence.get("id")));
                var fulfillment = data.db.find("outbound.order_fulfillment", scope, updated);
                data.db.audit("BACKORDER", "outbound_fulfillment", scope, previous, fulfillment);
                data.transition(scope, task, "BACKORDER", v("status", "CANCELLED"));
                picking.waveProgress(scope, number(allocation, "wave_id"), "BACKORDER", fulfillment);
            }
            var after = data.db.revise(SHORT, scope, ticket, v("status", "RECOUNT".equals(input.action()) ? "OPEN" : "RESOLVED"));
            data.db.audit(input.action(), "short_pick", scope, ticket, after);
            return after;
        });
    }

    private long backorder(Scope scope, Map<String,Object> ticket, Map<String,Object> allocation, Resolution input) {
        var policy = data.db.one("""
                SELECT allow_backorder,time_zone FROM config.outbound_policy_effective WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                """, scope, Map.of(), "Outbound policy");
        if (!Boolean.TRUE.equals(policy.get("allow_backorder"))) throw conflict("Warehouse policy disables order backorders.");
        if (input.backorderReasonId() == null || data.db.count("""
                SELECT count(*) FROM master.reason_code WHERE tenant_id=:tenant_id AND id=:reason AND status='ACTIVE' AND transaction_type='OTHER'
                """, scope, v("reason", input.backorderReasonId()))!=1) throw invalid("Choose an active backorder reason.");
        if (data.db.count("""
                SELECT count(*) FROM outbound.order_backorder WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND line_id=:line AND status='OPEN'
                """, scope, v("line", allocation.get("line_id")))>0) throw conflict("Resolve the existing open backorder before deferring more units.");
        reservations.backorderWaveRemainder(scope, number(allocation, "reservation_id"));
        reservations.protectSuspectStock(scope, number(ticket, "source_balance_id"), decimal(ticket, "quantity"), input.holdReasonId(), input.notes());
        LocalDate review = LocalDate.now(ZoneId.of((String) policy.get("time_zone"))).plusDays(1);
        var backorder = data.add("outbound.order_backorder", scope, v("order_id", allocation.get("order_id"), "line_id", allocation.get("line_id"),
                "quantity", ticket.get("quantity"), "reason_code_id", input.backorderReasonId(), "notes", input.notes().strip(), "review_date", review,
                "status", "OPEN"));
        data.db.audit("BACKORDER", "outbound_backorder", scope, null, backorder);
        var payload = present(backorder);
        payload.put("schema_version", 1);
        data.db.event("outbound.order.backordered", "outbound_order", scope, number(allocation, "order_id"), payload);
        return number(backorder, "id");
    }

    private long recount(Scope scope, Map<String,Object> ticket, Map<String,Object> allocation, Long reference) {
        if (reference == null || data.db.count("""
                SELECT count(*) FROM inventory.count_plan p JOIN inventory.count_location c ON c.plan_id=p.id
                JOIN inventory.inventory_balance b ON b.location_id=c.location_id
                WHERE p.tenant_id=:tenant_id AND p.warehouse_id=:warehouse_id AND p.id=:plan AND b.id=:balance
                  AND p.status IN ('SCHEDULED','OPEN','COMPLETED') AND (p.item_id IS NULL OR p.item_id=:item)
                """, scope, v("plan", reference, "balance", ticket.get("source_balance_id"), "item", allocation.get("item_id")))!=1) {
            throw invalid("Select a count covering the original stock location and item.");
        }
        return reference;
    }

    private Map<String,Object> restore(Scope scope, Map<String,Object> task) {
        return data.transition(scope, task, "RETRY", v("status", "READY", "assigned_actor_id", null));
    }

    private static long reference(Resolution input) {
        if (input.referenceId() == null) throw invalid("Supply the recovery location or replacement balance.");
        return input.referenceId();
    }
}
