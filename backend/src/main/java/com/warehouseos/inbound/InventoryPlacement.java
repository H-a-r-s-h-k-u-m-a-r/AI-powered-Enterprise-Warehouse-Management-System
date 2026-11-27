package com.warehouseos.inbound;

import java.math.BigDecimal;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import com.warehouseos.iam.Scope;
import static com.warehouseos.inbound.OpsDatabase.*;

/** Shared storage eligibility and capacity checks for inventory operations. */
@Component
@Profile("local")
public class InventoryPlacement {
    public record Slot(BigDecimal weight, BigDecimal volume) {}
    private final InboundPolicy policy;
    private final PutawayCapacity capacity;

    InventoryPlacement(InboundPolicy policy, PutawayCapacity capacity) {
        this.policy = policy;
        this.capacity = capacity;
    }

    public Slot require(Scope scope, Map<String, Object> position, Map<String, Object> item, long destination,
            BigDecimal quantity) {
        return require(scope, position, item, destination, quantity, null);
    }

    public Slot require(Scope scope, Map<String, Object> position, Map<String, Object> item, long destination,
            BigDecimal quantity, Long ignoredMovement) {
        return require(scope, position, item, destination, quantity, ignoredMovement, null);
    }

    public Slot require(Scope scope, Map<String, Object> position, Map<String, Object> item, long destination,
            BigDecimal quantity, Long ignoredMovement, Long ignoredReplenishment) {
        policy.requireLocation(scope, destination, "STORAGE");
        var incoming = v("item_id", position.get("item_id"), "lot_id", position.get("lot_id"), "quantity", quantity);
        var candidate = capacity.evaluate(scope, incoming, item, policy.required(scope), null, null, ignoredMovement, ignoredReplenishment).stream()
                .filter(slot -> slot.location() == destination).findFirst().orElseThrow(() -> conflict("Storage location is unavailable."));
        if (candidate.reason() != null) throw conflict("The storage destination rejected the quantity (" + candidate.reason() + ").");
        return new Slot(candidate.weight(), candidate.volume());
    }
}
