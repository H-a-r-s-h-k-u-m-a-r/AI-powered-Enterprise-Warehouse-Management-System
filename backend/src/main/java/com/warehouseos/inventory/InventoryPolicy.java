package com.warehouseos.inventory;

import java.math.BigDecimal;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
public class InventoryPolicy {
    static final String MANAGE = "inventory.policy";
    static final String TABLE = "inventory.inventory_policy";

    public record Settings(@NotNull @PositiveOrZero @Digits(integer = 18, fraction = 6) BigDecimal adjustmentThreshold,
            @NotNull Boolean restrictExpired, @NotNull @Min(0) @Max(3650) Integer nearExpiryDays,
            @NotNull @Min(1) @Max(36500) Integer ageYoungDays, @NotNull @Min(2) @Max(36501) Integer ageOldDays,
            @NotNull @Min(0) @Max(10080) Integer reconciliationWindowMinutes) {}

    private final OpsDatabase db;

    InventoryPolicy(OpsDatabase db) {
        this.db = db;
    }

    Map<String, Object> latest(Scope scope) {
        return db.optional("""
                SELECT * FROM inventory.inventory_policy WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                ORDER BY revision DESC LIMIT 1
                """, scope, Map.of());
    }

    @Transactional(readOnly = true)
    public Map<String, Object> read(long tenant, long warehouse) {
        var row = latest(db.scope(tenant, warehouse, INVENTORY_READ));
        return row == null ? v("revision", "0", "adjustment_threshold", "0", "restrict_expired", true,
                "near_expiry_days", 30, "age_young_days", 30, "age_old_days", 90, "reconciliation_window_minutes", 60)
                : present(row);
    }

    @Transactional
    public Map<String, Object> write(long tenant, long warehouse, String expected, Settings input) {
        var scope = db.scope(tenant, warehouse, MANAGE);
        db.lock(scope);
        var before = latest(scope);
        long version = before == null ? 0 : number(before, "revision");
        match(expected, version);
        validateDraft(input);
        var stored = db.insert(TABLE, scope, v("revision", version + 1, "adjustment_threshold", input.adjustmentThreshold(),
                "restrict_expired", input.restrictExpired(), "near_expiry_days", input.nearExpiryDays(),
                "age_young_days", input.ageYoungDays(), "age_old_days", input.ageOldDays(),
                "reconciliation_window_minutes", input.reconciliationWindowMinutes(), "actor_id", db.actor()));
        db.audit("CONFIGURE", "inventory_policy", scope, before, stored);
        return present(stored);
    }

    public static void validateDraft(Settings input) {
        if (input.ageYoungDays() >= input.ageOldDays()) throw invalid("Aging cutoffs must be in ascending order.");
    }
}
