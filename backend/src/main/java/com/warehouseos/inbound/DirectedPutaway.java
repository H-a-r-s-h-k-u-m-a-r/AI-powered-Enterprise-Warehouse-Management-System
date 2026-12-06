package com.warehouseos.inbound;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inventory.InventoryLedger;
import static com.warehouseos.inbound.InboundOrders.*;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
public class DirectedPutaway {
    record Plan(@NotNull @Positive Long balanceId) {}
    record Command(@Size(max = 80) String lpn, @Size(max = 80) String destination, @Size(max = 500) String notes) {}
    public record Rule(@NotNull @Positive Long zoneId, @NotNull @Min(1) @Max(999) Integer priority) {}
    public record Strategy(@NotBlank @Size(max = 40) String code, @NotNull @Pattern(regexp = "PRIORITY|CONSOLIDATE") String ordering,
            @Size(max = 100) List<@NotNull @Valid Rule> rules) {}

    private static final String REQUEST = "putaway.putaway_request";
    private static final String STRATEGY = "putaway.putaway_strategy";
    private static final String ASSIGNMENT = "putaway.putaway_assignment";
    private static final String TASK = "task.work_task";
    private final OpsDatabase db;
    private final InboundPolicy policy;
    private final InboundOrders orders;
    private final PutawayCapacity capacity;
    private final InventoryLedger stock;

    DirectedPutaway(OpsDatabase db, InboundPolicy policy, InboundOrders orders, PutawayCapacity capacity, InventoryLedger stock) {
        this.db = db;
        this.policy = policy;
        this.orders = orders;
        this.capacity = capacity;
        this.stock = stock;
    }

    @Transactional
    public Map<String, Object> plan(long tenant, long warehouse, Plan input) {
        var scope = lock(tenant, warehouse, PUTAWAY_EXECUTE);
        var balance = stockAtReceiving(scope, input.balanceId());
        stock.unlocked(scope, number(balance, "location_id"), null);
        var item = orders.item(scope, number(balance, "item_id"));
        var settings = policy.required(scope);
        var activeStrategy = strategy(scope);
        Long strategyId = activeStrategy == null ? null : number(activeStrategy, "id");
        var existing = db.optional("""
                SELECT * FROM putaway.putaway_request WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                  AND balance_id = :id
                """, scope, v("id", input.balanceId()));
        Map<String, Object> active;
        if (existing == null) {
            active = db.insert(REQUEST, scope, v("balance_id", input.balanceId(), "policy_id", number(settings, "id"),
                    "strategy_id", strategyId, "status", "OPEN", "actor_id", db.actor()));
            db.audit("OPEN", "putaway_request", scope, null, active);
        } else {
            requireStatus(existing, "OPEN", "NO_LOCATION");
            active = db.revise(REQUEST, scope, existing, v("status", "OPEN", "policy_id", number(settings, "id"),
                    "strategy_id", strategyId));
            db.audit("REPLAN", "putaway_request", scope, existing, active);
        }
        long id = number(active, "id");
        var candidates = capacity.evaluate(scope, balance, item, settings, strategyId, null);
        for (var candidate : candidates) {
            db.insert("putaway.putaway_candidate", scope, v("request_id", id, "attempt", number(active, "version"),
                    "location_id", candidate.location(), "priority", candidate.priority(),
                    "eligible", candidate.reason() == null, "reason", candidate.reason()));
        }
        var eligible = candidates.stream().filter(candidate -> candidate.reason() == null).toList();
        if (eligible.isEmpty()) {
            exception(scope, id, null, "NO_LOCATION", "No storage location satisfies current item and capacity rules.");
            var after = db.revise(REQUEST, scope, active, v("status", "NO_LOCATION"));
            db.audit("NO_LOCATION", "putaway_request", scope, active, after);
            return present(after);
        }
        String ordering = (String) (activeStrategy == null ? settings.get("putaway_order") : activeStrategy.get("ordering"));
        var chosen = ordering.equals("CONSOLIDATE") ? eligible.stream().filter(PutawayCapacity.Candidate::existingItem)
                .findFirst().orElse(eligible.getFirst()) : eligible.getFirst();
        stock.unlocked(scope, chosen.location(), null);
        var task = db.insert(TASK, scope, v("task_type", "PUTAWAY", "status", "ASSIGNED",
                "priority", number(settings, "default_priority"), "actor_id", db.actor()));
        long taskId = number(task, "id");
        var reservation = db.insert(ASSIGNMENT, scope, v("request_id", id, "task_id", taskId, "balance_id", input.balanceId(),
                "source_location_id", balance.get("location_id"), "destination_location_id", chosen.location(),
                "quantity", balance.get("quantity"), "reserved_weight_g", chosen.weight(), "reserved_volume_mm3", chosen.volume()));
        history(scope, task);
        var after = db.revise(REQUEST, scope, active, v("status", "ASSIGNED"));
        db.audit("ASSIGN", "putaway_request", scope, active, after);
        db.audit("CREATE", "work_task", scope, null, task);
        db.audit("RESERVE", "putaway_assignment", scope, null, reservation);
        db.event("putaway.task.created", "work_task", scope, taskId, reservation);
        after.put("task_id", taskId);
        after.put("destination_location_id", chosen.location());
        return present(after);
    }

    @Transactional
    public Map<String, Object> task(long tenant, long warehouse, long id, String version, String action, Command input) {
        var scope = lock(tenant, warehouse, PUTAWAY_EXECUTE);
        var task = db.find(TASK, scope, id);
        match(version, number(task, "version"));
        requireStatus(task, "ASSIGNED", "IN_PROGRESS");
        long actor = db.actor();
        if (task.get("assigned_actor_id") != null && number(task, "assigned_actor_id") != actor) {
            throw new org.springframework.security.access.AccessDeniedException("This task belongs to another operator.");
        }
        if (action.equals("assign") || action.equals("start")) {
            requireStatus(task, "ASSIGNED");
            return present(transition(scope, task, action.equals("assign") ? "ASSIGNED" : "IN_PROGRESS", actor));
        }
        var reservation = db.one("""
                SELECT * FROM putaway.putaway_assignment WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                  AND task_id = :task AND active
                """, scope, v("task", id), "Active putaway assignment");
        var request = db.find(REQUEST, scope, number(reservation, "request_id"));
        if (action.equals("confirm")) {
            requireStatus(task, "IN_PROGRESS");
            confirm(scope, reservation, input);
        } else if (action.equals("exception")) {
            if (input == null || trim(input.notes()) == null) throw invalid("Describe the putaway exception.");
            exception(scope, number(request, "id"), id, "TASK_EXCEPTION", input.notes().strip());
        }
        var release = db.one("""
                UPDATE putaway.putaway_assignment SET active = false WHERE tenant_id = :tenant_id
                  AND warehouse_id = :warehouse_id AND id = :id AND active RETURNING *
                """, scope, v("id", number(reservation, "id")), "Active reservation");
        db.audit("RELEASE", "putaway_assignment", scope, reservation, release);
        boolean completed = action.equals("confirm");
        var updated = db.revise(REQUEST, scope, request, v("status", completed ? "COMPLETED" : "OPEN"));
        db.audit(completed ? "COMPLETE" : "REOPEN", "putaway_request", scope, request, updated);
        var after = transition(scope, task, completed ? "COMPLETED" : action.equals("cancel") ? "CANCELLED" : "EXCEPTION", actor);
        return present(after);
    }

    private void confirm(Scope scope, Map<String, Object> reservation, Command input) {
        var balance = stockAtReceiving(scope, number(reservation, "balance_id"));
        long destination = number(reservation, "destination_location_id");
        var location = db.one("SELECT code FROM facility.location_master WHERE warehouse_id = :warehouse_id AND id = :id",
                scope, v("id", destination), "Putaway destination");
        if (input == null || !code(input.lpn()).equals(balance.get("lpn_code")) || !code(input.destination()).equals(location.get("code"))) {
            throw invalid("Scan the assigned LPN and destination.");
        }
        if (number(balance, "location_id") != number(reservation, "source_location_id")
                || decimal(balance, "quantity").compareTo(decimal(reservation, "quantity")) != 0) {
            throw conflict("The source inventory changed after assignment.");
        }
        var item = orders.item(scope, number(balance, "item_id"));
        var activeStrategy = strategy(scope);
        var settings = policy.required(scope);
        boolean eligible = capacity.evaluate(scope, balance, item, settings,
                activeStrategy == null ? null : number(activeStrategy, "id"), number(reservation, "id")).stream()
                .anyMatch(candidate -> candidate.location() == destination && candidate.reason() == null);
        if (!eligible) throw conflict("The destination is no longer compatible. Release the task and replan.");
        stock.move(scope, balance, destination);
        long id = number(reservation, "id");
        var confirmation = db.insert("putaway.putaway_confirmation", scope,
                v("assignment_id", id, "actor_id", db.actor(), "correlation_id", db.correlation()));
        db.audit("CONFIRM", "putaway_confirmation", scope, null, confirmation);
        db.event("putaway.completed", "putaway_assignment", scope, id, reservation);
    }

    @Transactional
    public Map<String, Object> strategy(long tenant, long warehouse, Strategy input) {
        var scope = lock(tenant, warehouse, POLICY_WRITE);
        if (strategy(scope) != null) throw conflict("Deactivate the current strategy before creating another.");
        validateStrategy(scope, input);
        return install(scope, input, latestRevision(scope) + 1);
    }

    @Transactional(readOnly = true)
    public void validateDraft(long tenant, long warehouse, Strategy input) {
        validateStrategy(db.scope(tenant, warehouse, POLICY_WRITE), input);
    }

    @Transactional
    public Map<String,Object> replaceStrategy(long tenant, long warehouse, String expected, Strategy input) {
        var scope = lock(tenant, warehouse, POLICY_WRITE);
        long revision = latestRevision(scope);
        match(expected, revision);
        validateStrategy(scope, input);
        if (db.count("""
                SELECT count(*) FROM putaway.putaway_assignment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND active
                """, scope, Map.of()) != 0) throw conflict("Complete or release active putaway assignments before replacing the strategy.");
        var active = strategy(scope);
        if (active != null) retire(scope, active);
        return install(scope, input, revision + 1);
    }

    private long latestRevision(Scope scope) {
        return db.count("""
                SELECT coalesce(max(revision),0) FROM putaway.putaway_strategy WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                """, scope, Map.of());
    }

    private void validateStrategy(Scope scope, Strategy input) {
        if (db.count("""
                SELECT count(*) FROM putaway.putaway_strategy WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND code=:code
                """, scope, v("code",code(input.code()))) != 0) throw conflict("Choose a new putaway strategy code.");
        var zones = new java.util.HashSet<Long>();
        for (var rule : input.rules() == null ? List.<Rule>of() : input.rules()) {
            if (!zones.add(rule.zoneId())) throw invalid("Select each putaway zone once.");
            db.one("SELECT id FROM facility.warehouse_zone WHERE warehouse_id = :warehouse_id AND id = :id",
                    scope, v("id", rule.zoneId()), "Zone in this warehouse");
        }
    }

    private Map<String,Object> install(Scope scope, Strategy input, long revision) {
        var strategy = db.insert(STRATEGY, scope, v("code", code(input.code()), "ordering", input.ordering(),
                "status", "ACTIVE", "revision", revision, "actor_id", db.actor()));
        long id = number(strategy, "id");
        for (var rule : input.rules() == null ? List.<Rule>of() : input.rules()) {
            var saved = db.insert("putaway.putaway_rule", scope, v("strategy_id", id, "zone_id", rule.zoneId(),
                    "priority", rule.priority(), "status", "ACTIVE", "actor_id", db.actor()));
            db.audit("CREATE", "putaway_rule", scope, null, saved);
        }
        db.audit("CREATE", "putaway_strategy", scope, null, strategy);
        return present(strategy);
    }

    @Transactional
    public Map<String, Object> deactivate(long tenant, long warehouse, long id, String revision) {
        var scope = lock(tenant, warehouse, POLICY_WRITE);
        var before = db.find(STRATEGY, scope, id);
        match(revision, number(before, "version"));
        requireStatus(before, "ACTIVE");
        return present(retire(scope, before));
    }

    private Map<String,Object> retire(Scope scope, Map<String,Object> before) {
        var after = db.revise(STRATEGY, scope, before, v("status", "INACTIVE"));
        db.audit("DEACTIVATE", "putaway_strategy", scope, before, after);
        return after;
    }

    private Map<String, Object> strategy(Scope scope) {
        return db.optional("""
                SELECT * FROM putaway.putaway_strategy WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                  AND status = 'ACTIVE'
                """, scope, Map.of());
    }

    private Map<String, Object> stockAtReceiving(Scope scope, long id) {
        var balance = db.one("""
                SELECT b.*, d.item_id, d.lot_id, lpn.code AS lpn_code, lot.expiration_date
                FROM inventory.inventory_balance b JOIN inventory.lpn_detail d ON d.id = b.detail_id
                JOIN inventory.inventory_lpn lpn ON lpn.id = d.lpn_id
                LEFT JOIN inventory.inventory_lot lot ON lot.id = d.lot_id
                WHERE b.tenant_id = :tenant_id AND b.warehouse_id = :warehouse_id AND b.id = :id
                """, scope, v("id", id), "Inventory balance");
        requireStatus(balance, "AVAILABLE");
        policy.requireLocation(scope, number(balance, "location_id"), "RECEIVING");
        if (balance.get("expiration_date") != null && !LocalDate.parse(balance.get("expiration_date").toString())
                .isAfter(LocalDate.now(ZoneOffset.UTC))) throw conflict("Expired stock cannot be put away as available.");
        return balance;
    }

    private Map<String, Object> transition(Scope scope, Map<String, Object> before, String status, long actor) {
        var after = db.revise(TASK, scope, before, v("status", status, "assigned_actor_id", actor));
        if (!before.get("status").equals(status)) history(scope, after);
        db.audit(status, "work_task", scope, before, after);
        return after;
    }

    private void history(Scope scope, Map<String, Object> task) {
        db.insert("task.task_status_history", scope, v("task_id", number(task, "id"), "status", task.get("status"),
                "actor_id", db.actor()));
    }

    private void exception(Scope scope, long request, Long task, String kind, String detail) {
        var written = db.insert("putaway.putaway_exception", scope, v("request_id", request, "task_id", task, "kind", kind,
                "detail", detail, "actor_id", db.actor()));
        db.audit("OPEN", "putaway_exception", scope, null, written);
    }

    private Scope lock(long tenant, long warehouse, String permission) {
        var scope = db.scope(tenant, warehouse, permission);
        db.lock(scope);
        return scope;
    }
}
