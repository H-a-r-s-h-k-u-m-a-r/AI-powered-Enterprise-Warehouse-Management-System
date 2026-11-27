package com.warehouseos.inventory;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
public class InventoryReservations {
    static final String RESERVE = "inventory.reserve";
    private static final String RESERVATION = "inventory.reservation";

    record Demand(@NotNull @Positive Long itemId, @NotBlank @Pattern(regexp = "INTERNAL|EXTERNAL|FULFILLMENT") String source,
            @NotBlank @Size(max = 120) String reference,
            @NotNull @Positive @Digits(integer = 18, fraction = 6) BigDecimal quantity) {}
    record Request(@NotNull @Positive Long demandId, @NotNull @Positive Long balanceId,
            @NotNull @Positive @Digits(integer = 18, fraction = 6) BigDecimal quantity,
            @NotNull Boolean allowPartial, @NotNull OffsetDateTime expiresAt) {}
    record Consume(@NotNull @Positive @Digits(integer = 18, fraction = 6) BigDecimal quantity,
            @Size(max = 1000) List<@NotBlank @Size(max = 80) String> serials) {}

    private final OpsDatabase db;
    private final InventoryLedger ledger;

    InventoryReservations(OpsDatabase db, InventoryLedger ledger) {
        this.db = db;
        this.ledger = ledger;
    }

    @Transactional
    public Map<String, Object> demand(long tenant, long warehouse, Demand input) {
        var scope = write(tenant, warehouse);
        return present(register(scope,input.itemId(),input.source(),input.reference().strip(),input.quantity()));
    }

    @Transactional
    public JsonNode reserve(long tenant, long warehouse, String key, Request input) {
        var scope = write(tenant, warehouse);
        return db.replay(scope,"INVENTORY_RESERVE",key,input,() -> reserveAvailable(scope,input,false));
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public long registerWaveDemand(Scope scope,long item,String reference,BigDecimal quantity) {
        requireWave(scope,"wave.release");
        return number(register(scope,item,"WAVE",reference,quantity),"id");
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public Map<String,Object> reserveWave(Scope scope,long demand,long balance,BigDecimal quantity,OffsetDateTime expiry) {
        requireWave(scope,"wave.release");
        return reserveAvailable(scope,new Request(demand,balance,quantity,false,expiry),true);
    }

    private Map<String,Object> register(Scope scope,long item,String source,String reference,BigDecimal quantity) {
        ledger.requireActiveItem(scope,item);
        var row=db.insert("inventory.demand_reference",scope,v("item_id",item,"source",source,"business_reference",reference,
                "requested_quantity",quantity,"actor_id",db.actor()));
        db.audit("REGISTER","inventory_demand",scope,null,row);
        return row;
    }

    private Map<String,Object> reserveAvailable(Scope scope,Request input,boolean wave) {
        if (!input.expiresAt().isAfter(OffsetDateTime.now(ZoneOffset.UTC))) throw invalid("Reservation expiry must be in the future.");
        var demand = db.find("inventory.demand_reference", scope, input.demandId());
        if (wave!="WAVE".equals(demand.get("source"))) throw conflict("Wave demand requires the wave reservation workflow.");
            var position = ledger.position(scope, input.balanceId());
            ledger.unlocked(scope, number(position,"location_id"), null);
            if (number(demand, "item_id") != number(position, "item_id")) throw invalid("The balance item must match its demand.");
            ledger.requireActiveItem(scope, number(position, "item_id"));
            if (db.count("""
                    SELECT count(*) FROM inventory.reservation WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                      AND demand_id=:demand AND balance_id=:balance AND status='ACTIVE' AND expires_at>statement_timestamp()
                    """, scope, v("demand", input.demandId(), "balance", input.balanceId())) > 0) {
                throw conflict("This demand already has an active reservation on this balance.");
            }
            var promised = db.one("""
                    SELECT COALESCE(sum(consumed_quantity + CASE WHEN status='ACTIVE' AND expires_at>statement_timestamp()
                             THEN remaining_quantity ELSE 0 END),0) AS quantity
                    FROM inventory.reservation WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND demand_id=:id
                    """, scope, v("id", input.demandId()), "Demand usage");
            var unfilled = decimal(demand, "requested_quantity").subtract(decimal(promised, "quantity"));
            var granted = input.quantity().min(unfilled).min(decimal(position, "allocatable_quantity"));
            if (granted.signum() <= 0 || !input.allowPartial() && granted.compareTo(input.quantity()) != 0) {
                throw conflict("The eligible stock or remaining demand is insufficient.");
            }
            if (ledger.tracked(scope, position) && granted.stripTrailingZeros().scale() > 0) {
                throw invalid("Serial-tracked quantities must be whole base units.");
            }
            var row = db.insert(RESERVATION, scope, v("demand_id", input.demandId(), "balance_id", input.balanceId(),
                    "item_id", demand.get("item_id"), "reserved_quantity", granted, "remaining_quantity", granted,
                    "expires_at", input.expiresAt(), "status", "ACTIVE", "actor_id", db.actor()));
            changeHistory(scope, null, row, "RESERVE", granted, "inventory.reserved");
        return row;
    }

    @Transactional
    public JsonNode consume(long tenant, long warehouse, long id, String expected, String key, Consume input) {
        var scope = write(tenant, warehouse);
        return db.replay(scope, "INVENTORY_CONSUME", key, v("id", id, "input", input), () -> {
            var before = active(scope, id, expected);
            requireOrdinaryDemand(scope,before);
            var available = decimal(before, "remaining_quantity");
            if (!live(scope, id)) throw conflict("The reservation has expired.");
            if (input.quantity().compareTo(available) > 0) throw conflict("Quantity exceeds this reservation.");
            var position = ledger.position(scope, number(before, "balance_id"));
            ledger.requireActiveItem(scope, number(position, "item_id"));
            if (!Boolean.TRUE.equals(position.get("eligible"))
                    || decimal(position, "quantity").subtract(decimal(position, "held_quantity"))
                        .compareTo(decimal(position, "reserved_quantity")) < 0) {
                throw conflict("Reserved inventory is no longer eligible for consumption.");
            }
            ledger.removeSerials(scope, position, input.quantity(), input.serials(), null);
            var remaining = available.subtract(input.quantity());
            var after = db.revise(RESERVATION, scope, before, v("remaining_quantity", remaining,
                    "consumed_quantity", decimal(before, "consumed_quantity").add(input.quantity()),
                    "status", remaining.signum() == 0 ? "CONSUMED" : "ACTIVE"));
            ledger.change(scope, position, input.quantity().negate(), "CONSUME", "reservation", id, null);
            changeHistory(scope, before, after, "CONSUME", input.quantity(), null);
            return after;
        });
    }

    @Transactional
    public Map<String, Object> release(long tenant, long warehouse, long id, String expected, String action) {
        var scope = write(tenant, warehouse);
        var before = active(scope, id, expected);
        requireOrdinaryDemand(scope,before);
        String status = switch (action) {
            case "cancel" -> "CANCELLED";
            case "release" -> "RELEASED";
            case "expire" -> "EXPIRED";
            default -> throw invalid("Unknown reservation operation.");
        };
        if ("EXPIRED".equals(status) && live(scope, id)) throw conflict("The reservation is still within its lifetime.");
        return present(close(scope,before,status,action.toUpperCase(java.util.Locale.ROOT)));
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public Map<String,Object> cancelWave(Scope scope,long reservation) {
        requireWave(scope,"wave.cancel");
        var before=db.find(RESERVATION,scope,reservation);
        var demand=db.find("inventory.demand_reference",scope,number(before,"demand_id"));
        if (!"WAVE".equals(demand.get("source")) || !"ACTIVE".equals(before.get("status"))
                || decimal(before,"consumed_quantity").signum()!=0 || decimal(before,"remaining_quantity").compareTo(decimal(before,"reserved_quantity"))!=0) {
            throw conflict("The wave reservation has advanced beyond safe cancellation.");
        }
        return close(scope,before,"CANCELLED","CANCEL");
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public Map<String, Object> waveStock(Scope scope, long reservation, String permission) {
        requireWave(scope, permission);
        var reserved = db.find(RESERVATION, scope, reservation);
        var demand = db.find("inventory.demand_reference", scope, number(reserved, "demand_id"));
        if (!"WAVE".equals(demand.get("source")) || !"ACTIVE".equals(reserved.get("status")) || !live(scope, reservation)) {
            throw conflict("A live wave reservation is required.");
        }
        var source = ledger.position(scope, number(reserved, "balance_id"));
        if (number(source, "item_id") != number(reserved, "item_id") || !Boolean.TRUE.equals(source.get("eligible"))
                || decimal(source, "quantity").subtract(decimal(source, "held_quantity"))
                    .compareTo(decimal(source, "reserved_quantity")) < 0) {
            throw conflict("The reserved source is unavailable.");
        }
        ledger.unlocked(scope, number(source, "location_id"), null);
        return source;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public Map<String, Object> replenishWave(Scope scope, long reservation, long destination, String lpnCode,
            List<String> serials, long request) {
        var source = waveStock(scope, reservation, "execution.replenish");
        var reserved = db.find(RESERVATION, scope, reservation);
        if (number(source, "location_id") == destination) throw conflict("Transfer the reserved remainder to a different location.");
        var original = db.find("inventory.inventory_lpn", scope, number(source, "lpn_id"));
        var target = ledger.newLpn(scope, InventoryLedger.code(lpnCode), (String) original.get("kind"));
        var quantity = decimal(reserved, "remaining_quantity");
        var moved = ledger.transferExecution(scope, source, destination, number(target, "id"), "AVAILABLE",
                quantity, serials, "replenishment", request);
        var after = db.revise(RESERVATION, scope, reserved, v("balance_id", moved.get("id")));
        changeHistory(scope, reserved, after, "RELOCATE", quantity, "inventory.reservation.relocated");
        return moved;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public Map<String, Object> pickWave(Scope scope, long reservation, long destination, long toteLpn,
            BigDecimal quantity, List<String> serials, long task) {
        var source = waveStock(scope, reservation, "execution.pick");
        var reserved = db.find(RESERVATION, scope, reservation);
        if (quantity.signum()<=0 || quantity.compareTo(decimal(reserved, "remaining_quantity"))>0) {
            throw conflict("Pick quantity exceeds the remaining reservation.");
        }
        var target = ledger.transferExecution(scope, source, destination, toteLpn, "OUTBOUND",
                quantity, serials, "picking", task);
        var remaining = decimal(reserved, "remaining_quantity").subtract(quantity);
        var after = db.revise(RESERVATION, scope, reserved, v("remaining_quantity", remaining,
                "consumed_quantity", decimal(reserved, "consumed_quantity").add(quantity),
                "status", remaining.signum()==0 ? "CONSUMED" : "ACTIVE"));
        changeHistory(scope, reserved, after, "CONSUME", quantity, "inventory.reservation.picked");
        return target;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public Map<String,Object> reallocateWave(Scope scope, long reservation, long replacement) {
        var before = waveRemainder(scope, reservation);
        var original = ledger.position(scope, number(before, "balance_id"));
        var target = ledger.position(scope, replacement);
        ledger.unlocked(scope, number(target, "location_id"), null);
        ledger.requireNoMovement(scope, replacement);
        if (replacement == number(original, "id") || number(before, "item_id") != number(target, "item_id")
                || !java.util.Objects.equals(original.get("lot_id"), target.get("lot_id"))
                || decimal(target, "allocatable_quantity").compareTo(decimal(before, "remaining_quantity"))<0
                || !live(scope, reservation)) throw conflict("Choose sufficient live, uncommitted stock of the same item and lot.");
        var after = db.revise(RESERVATION, scope, before, v("balance_id", replacement));
        changeHistory(scope, before, after, "RELOCATE", decimal(before, "remaining_quantity"), "inventory.reservation.reallocated");
        return after;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void reversePickedWave(Scope scope, long reservation, long original, long toteBalance,
            BigDecimal quantity, List<String> serials, long proof) {
        requireWave(scope, "execution.resolve");
        var before = db.find(RESERVATION, scope, reservation);
        var demand = db.find("inventory.demand_reference", scope, number(before, "demand_id"));
        if (!"WAVE".equals(demand.get("source")) || !List.of("ACTIVE", "CONSUMED").contains(before.get("status"))
                || number(before, "balance_id")!=original || quantity.compareTo(decimal(before, "consumed_quantity"))>0
                || !live(scope, reservation)) throw conflict("The original live reservation must still cover the reversal.");
        var source = ledger.position(scope, original);
        ledger.returnPick(scope, source, toteBalance, quantity, serials, proof);
        var next = db.revise(RESERVATION, scope, before, v("remaining_quantity", decimal(before, "remaining_quantity").add(quantity),
                "consumed_quantity", decimal(before, "consumed_quantity").subtract(quantity), "status", "ACTIVE"));
        changeHistory(scope, before, next, "RETURN", quantity, "inventory.reservation.restored");
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public Map<String,Object> backorderWaveRemainder(Scope scope, long reservation) {
        return close(scope, waveRemainder(scope, reservation), "RELEASED", "RELEASE");
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void protectSuspectStock(Scope scope, long balance, BigDecimal quantity, Long reason, String notes) {
        requireWave(scope, "execution.resolve");
        var position = ledger.position(scope, balance);
        var free = decimal(position, "quantity").subtract(decimal(position, "reserved_quantity"));
        var amount = quantity.min(free);
        if (amount.signum()<=0 || decimal(position, "held_quantity").compareTo(amount)>=0) return;
        if (position.get("hold_id") != null) throw conflict("Review the existing hold before releasing the suspect stock.");
        if (reason == null || db.count("""
                SELECT count(*) FROM master.reason_code WHERE tenant_id=:tenant_id AND id=:id AND status='ACTIVE' AND transaction_type='HOLD'
                """, scope, v("id", reason))!=1) throw invalid("Select an active inventory hold reason for the suspect quantity.");
        ledger.requireNoMovement(scope, balance);
        var hold = db.insert("inventory.inventory_hold", scope, v("balance_id", balance, "reason", "MANUAL",
                "held_quantity", amount, "reason_code_id", reason, "justification", notes.strip(), "actor_id", db.actor()));
        db.audit("CREATE", "inventory_hold", scope, null, hold);
        ledger.holdTransition(scope, hold, amount, true);
    }

    private Map<String,Object> waveRemainder(Scope scope, long id) {
        requireWave(scope, "execution.resolve");
        var before = db.find(RESERVATION, scope, id);
        var demand = db.find("inventory.demand_reference", scope, number(before, "demand_id"));
        if (!"WAVE".equals(demand.get("source")) || !"ACTIVE".equals(before.get("status"))) {
            throw conflict("A wave reservation with an outstanding quantity is required.");
        }
        return before;
    }

    private Map<String,Object> close(Scope scope,Map<String,Object> before,String status,String action) {
        var after=db.revise(RESERVATION,scope,before,v("remaining_quantity",BigDecimal.ZERO,"status",status));
        changeHistory(scope,before,after,action,decimal(before,"remaining_quantity"),"inventory.reservation.released");
        return after;
    }

    private void requireOrdinaryDemand(Scope scope,Map<String,Object> row) {
        var demand=db.find("inventory.demand_reference",scope,number(row,"demand_id"));
        if ("WAVE".equals(demand.get("source"))) throw conflict("This reservation is managed by a released wave.");
    }

    private void requireWave(Scope scope,String permission) {
        if (!db.can(scope,permission)) throw new AccessDeniedException("The wave permission is required.");
        db.lock(scope);
    }

    private void changeHistory(Scope scope, Map<String, Object> before, Map<String, Object> after, String action,
            BigDecimal amount, String event) {
        long id = number(after, "id");
        var history = db.insert("inventory.reservation_history", scope, v("reservation_id", id, "action", action,
                "quantity", amount, "correlation_id", db.correlation(), "actor_id", db.actor()));
        db.audit(action, "inventory_reservation", scope, before, after);
        if (event != null) {
            var payload = v("reservation_id", id, "demand_id", after.get("demand_id"), "balance_id", after.get("balance_id"),
                    "quantity", amount, "status", after.get("status"), "history_id", history.get("id"));
            db.event(event, "inventory_reservation", scope, id, payload);
        }
    }

    private Map<String, Object> active(Scope scope, long id, String expected) {
        var row = db.find(RESERVATION, scope, id);
        match(expected, number(row, "version"));
        if (!"ACTIVE".equals(row.get("status"))) throw conflict("This reservation is closed.");
        return row;
    }

    private boolean live(Scope scope, long id) {
        return db.count("""
                SELECT count(*) FROM inventory.reservation WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND id=:id AND expires_at>statement_timestamp()
                """, scope, v("id", id)) == 1;
    }

    private Scope write(long tenant, long warehouse) {
        var scope = db.scope(tenant, warehouse, RESERVE);
        db.lock(scope);
        return scope;
    }
}
