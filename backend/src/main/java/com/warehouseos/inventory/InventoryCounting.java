package com.warehouseos.inventory;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class InventoryCounting {
    static final String COUNT = "inventory.count";
    private static final String PLAN = "inventory.count_plan";
    private static final String TASK = "inventory.count_task";
    private static final String VARIANCE = "inventory.count_variance";

    record Plan(@NotBlank @Size(max=80) String code, @NotBlank @Pattern(regexp="CYCLE|PHYSICAL") String kind,
            OffsetDateTime scheduledAt, @Positive Long itemId,
            @NotEmpty @Size(max=100) List<@NotNull @Positive Long> locationIds) {}
    record Count(@NotBlank @Size(max=80) String location, @Size(max=80) String lpn,
            @NotNull @PositiveOrZero @Digits(integer=18, fraction=6) BigDecimal quantity) {}
    record Approval(@NotNull @Positive Long reasonCodeId, @NotBlank @Size(max=500) String notes,
            @Size(max=1000) List<@NotBlank @Size(max=80) String> serials) {}

    private final OpsDatabase db;
    private final InventoryLedger ledger;
    private final InventoryCorrections corrections;

    InventoryCounting(OpsDatabase db, InventoryLedger ledger, InventoryCorrections corrections) {
        this.db = db; this.ledger = ledger; this.corrections = corrections;
    }

    @Transactional
    public Map<String, Object> create(long tenant, long warehouse, Plan input) {
        var scope = lock(tenant, warehouse, COUNT);
        if ("PHYSICAL".equals(input.kind()) && input.itemId() != null) throw invalid("Physical sessions cover all items in selected locations.");
        if (new HashSet<>(input.locationIds()).size() != input.locationIds().size()) throw invalid("Select each count location once.");
        if (input.itemId() != null) ledger.requireActiveItem(scope, input.itemId());
        var plan = db.insert(PLAN, scope, v("code", InventoryLedger.code(input.code()), "kind", input.kind(),
                "scheduled_at", input.scheduledAt() == null ? now() : input.scheduledAt(),
                "item_id", input.itemId(), "status", "SCHEDULED", "actor_id", db.actor()));
        long id = number(plan, "id");
        for (long location : input.locationIds()) {
            db.one("SELECT id FROM facility.location_master WHERE warehouse_id=:warehouse_id AND id=:location",
                    scope, v("location", location), "Count location in this warehouse");
            var row = db.insert("inventory.count_location", scope, v("plan_id", id, "location_id", location));
            db.audit("SCOPE", "count_location", scope, null, row);
        }
        if ("PHYSICAL".equals(input.kind())) {
            var session = db.insert("inventory.physical_session", scope, v("plan_id", id, "actor_id", db.actor()));
            db.audit("CREATE", "physical_session", scope, null, session);
        }
        db.audit("CREATE", "inventory_count", scope, null, plan);
        return present(plan);
    }

    @Transactional
    public Map<String, Object> action(long tenant, long warehouse, long id, String version, String action) {
        var scope = lock(tenant, warehouse, COUNT);
        var plan = db.find(PLAN, scope, id);
        match(version, number(plan, "version"));
        String status = (String) plan.get("status");
        if ("open".equals(action)) {
            state(status, "SCHEDULED");
            if (db.count("SELECT count(*) FROM inventory.count_plan WHERE id=:id AND scheduled_at <= statement_timestamp()",
                    scope, v("id", id)) != 1) throw conflict("The scheduled count time has not arrived.");
            open(scope, plan);
            var after = db.revise(PLAN, scope, plan, v("status", "OPEN", "opened_at", now()));
            db.audit("OPEN", "inventory_count", scope, plan, after);
            return present(after);
        }
        boolean complete = "complete".equals(action);
        if (complete) {
            state(status, "OPEN");
            if (tasksWith(scope, id, "status NOT IN ('COUNTED','APPROVED')") > 0) throw conflict("Count all tasks and resolve every variance.");
        } else {
            if (!List.of("OPEN","SCHEDULED").contains(status)) throw conflict("This count is closed.");
            if (tasksWith(scope, id, "status='APPROVED'") > 0) throw conflict("Complete a count after an approved stock correction.");
        }
        db.execute("""
                UPDATE inventory.count_location SET released_at=clock_timestamp()
                 WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND plan_id=:id
                   AND locked_at IS NOT NULL AND released_at IS NULL
                """, scope, v("id", id));
        if (!complete) {
            db.execute("""
                    UPDATE inventory.count_variance SET status='CANCELLED', version=version+1
                     WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND status='OPEN'
                       AND task_id IN (SELECT id FROM inventory.count_task WHERE plan_id=:plan)
                    """, scope, v("plan", id));
        }
        var next = db.revise(PLAN, scope, plan, v("status", complete ? "COMPLETED" : "CANCELLED", "closed_at", now()));
        db.audit(complete ? "COMPLETE" : "CANCEL", "inventory_count", scope, plan, next);
        if (complete) db.event("inventory.count.completed", "inventory_count", scope, id, next);
        return present(next);
    }

    private void open(Scope scope, Map<String, Object> plan) {
        long id = number(plan, "id");
        var locations = db.rows("""
                SELECT * FROM inventory.count_location WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND plan_id=:id ORDER BY location_id
                """, scope, v("id", id));
        for (var row : locations) {
            long location = number(row, "location_id");
            ledger.unlocked(scope, location, null);
            if (db.count("""
                    SELECT (SELECT count(*) FROM putaway.putaway_assignment
                       WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND active
                       AND (source_location_id=:location OR destination_location_id=:location))
                       + (SELECT count(*) FROM inventory.movement_line m JOIN inventory.movement_request r ON r.id=m.movement_id
                          WHERE m.tenant_id=:tenant_id AND m.warehouse_id=:warehouse_id AND m.active
                            AND (r.source_location_id=:location OR m.destination_location_id=:location))
                       + (SELECT count(*) FROM replenishment.request r
                          WHERE r.tenant_id=:tenant_id AND r.warehouse_id=:warehouse_id AND r.status='PLANNED'
                            AND (r.source_location_id=:location OR r.destination_location_id=:location))
                    """, scope, v("location", location)) > 0) throw conflict("Resolve active placement tasks at the count locations first.");
            db.execute("""
                    UPDATE inventory.count_location SET locked_at=clock_timestamp()
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id
                    """, scope, v("id", row.get("id")));
            var positions = db.rows("""
                    SELECT * FROM inventory.position WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                      AND location_id=:location AND quantity>0 AND (CAST(:item AS bigint) IS NULL OR item_id=:item)
                    ORDER BY id
                    """, scope, v("location", location, "item", plan.get("item_id")));
            if (positions.isEmpty()) task(scope, id, location, null);
            else for (var position : positions) task(scope, id, location, position);
        }
    }

    @Transactional
    public Map<String, Object> start(long tenant, long warehouse, long id, String version) {
        var scope = lock(tenant, warehouse, COUNT);
        var task = db.find(TASK, scope, id);
        match(version, number(task, "version"));
        requireOpenPlan(scope, task);
        state(task.get("status"), "OPEN");
        var next = db.revise(TASK, scope, task, v("status", "COUNTING", "counter_id", db.actor()));
        db.audit("ASSIGN", "count_task", scope, blind(task), blind(next));
        return present(blind(next));
    }

    @Transactional
    public JsonNode submit(long tenant, long warehouse, long id, String version, String key, Count input) {
        var scope = lock(tenant, warehouse, COUNT);
        return db.replay(scope, "INVENTORY_COUNT", key, v("id", id, "input", input), () -> {
            var task = db.find(TASK, scope, id);
            match(version, number(task, "version"));
            requireOpenPlan(scope, task);
            state(task.get("status"), "COUNTING");
            if (db.actor() != number(task,"counter_id")) throw new AccessDeniedException("This count belongs to another operator.");
            var location = db.one("SELECT code FROM facility.location_master WHERE warehouse_id=:warehouse_id AND id=:id",
                    scope, v("id", task.get("location_id")), "Count location");
            if (!InventoryLedger.code(input.location()).equals(location.get("code"))) throw invalid("Scan the assigned count location.");
            if (task.get("balance_id") != null) {
                var position = ledger.position(scope, number(task, "balance_id"));
                if (!InventoryLedger.code(input.lpn()).equals(position.get("lpn_code"))) throw invalid("Scan the assigned LPN.");
                if (number(task,"balance_version") != number(position,"version")) throw conflict("The count snapshot changed.");
            } else if (input.quantity().signum() != 0) {
                throw invalid("This empty-location task confirms zero stock. Investigate the discovered LPN before closing the count.");
            }
            var result = db.insert("inventory.count_result", scope, v("task_id", id, "attempt", task.get("attempt"),
                    "counted_quantity", input.quantity(), "actor_id", db.actor(), "correlation_id", db.correlation()));
            var delta = input.quantity().subtract(decimal(task,"expected_quantity"));
            if (delta.signum() != 0) {
                var variance = db.insert(VARIANCE, scope, v("task_id", id, "result_id", result.get("id"),
                        "delta", delta, "status", "OPEN"));
                db.audit("REVIEW", "count_variance", scope, null, variance);
            }
            var next = db.revise(TASK, scope, task, v("status", delta.signum() == 0 ? "COUNTED" : "VARIANCE"));
            db.audit("COUNT", "count_task", scope, blind(task), blind(next));
            db.audit("SUBMIT", "count_result", scope, null, result);
            return blind(next);
        });
    }

    @Transactional
    public Map<String, Object> review(long tenant, long warehouse, long id, String expected, boolean recount, Approval input) {
        var scope = lock(tenant, warehouse, InventoryCorrections.APPROVE);
        var variance = db.find(VARIANCE, scope, id);
        match(expected, number(variance,"version"));
        state(variance.get("status"), "OPEN");
        var task = db.find(TASK, scope, number(variance,"task_id"));
        requireOpenPlan(scope, task);
        state(task.get("status"), "VARIANCE");
        var result = db.find("inventory.count_result", scope, number(variance,"result_id"));
        if (number(result,"actor_id") == db.actor()) throw conflict("A different operator must review the blind count.");
        Map<String, Object> revised;
        if (recount) {
            revised = db.revise(VARIANCE, scope, variance, v("status", "RECOUNT", "reviewer_id", db.actor()));
            var next = db.revise(TASK, scope, task, v("status", "OPEN", "counter_id", null, "attempt", number(task,"attempt")+1));
            db.audit("RECOUNT", "count_task", scope, blind(task), blind(next));
        } else {
            if (input == null) throw invalid("A reason code and approval notes are required.");
            var details = new InventoryCorrections.Line(number(task,"balance_id"), decimal(variance,"delta"), input.serials());
            var adjustment = corrections.request(scope, new InventoryCorrections.Adjustment(input.reasonCodeId(),
                    input.notes(), List.of(details)), true, number(result,"actor_id"));
            var approved = corrections.decide(scope, adjustment, true);
            corrections.execute(scope, approved, number(task,"plan_id"));
            revised = db.revise(VARIANCE, scope, variance, v("status","APPROVED","reviewer_id",db.actor(),
                    "adjustment_id", adjustment.get("id")));
            var next = db.revise(TASK, scope, task, v("status", "APPROVED"));
            db.audit("APPROVE", "count_task", scope, blind(task), blind(next));
            db.event("inventory.variance.approved", "count_variance", scope, id, revised);
        }
        db.audit(recount ? "RECOUNT" : "APPROVE", "count_variance", scope, variance, revised);
        return present(revised);
    }

    private long tasksWith(Scope scope, long id, String predicate) {
        return db.count("SELECT count(*) FROM inventory.count_task WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id"
                + " AND plan_id=:id AND " + predicate, scope, v("id", id));
    }

    private void task(Scope scope, long plan, long location, Map<String, Object> position) {
        var task = db.insert(TASK, scope, v("plan_id", plan, "location_id", location,
                "balance_id", position == null ? null : position.get("id"),
                "balance_version", position == null ? null : position.get("version"),
                "expected_quantity", position == null ? BigDecimal.ZERO : position.get("quantity"), "status", "OPEN"));
        db.audit("CREATE", "count_task", scope, null, blind(task));
    }

    private void requireOpenPlan(Scope scope, Map<String, Object> task) {
        state(db.find(PLAN, scope, number(task,"plan_id")).get("status"), "OPEN");
    }

    private static Map<String, Object> blind(Map<String, Object> task) {
        var copy = new java.util.LinkedHashMap<>(task);
        copy.remove("expected_quantity");
        copy.remove("balance_version");
        return copy;
    }

    private static void state(Object actual, String required) {
        if (!required.equals(actual)) throw conflict("This count operation requires state " + required + ".");
    }

    private Scope lock(long tenant, long warehouse, String permission) {
        var scope = db.scope(tenant, warehouse, permission);
        db.lock(scope);
        return scope;
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC);
    }
}
