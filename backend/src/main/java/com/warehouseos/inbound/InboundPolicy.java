package com.warehouseos.inbound;

import java.math.BigDecimal;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.iam.Scope;

import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
public class InboundPolicy {
    public record Write(@NotNull @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 4) BigDecimal overReceiptPercent,
            @NotNull @Pattern(regexp = "BLOCK|EXCEPTION") String underReceipt, @NotNull Boolean requireAsn,
            @NotNull Boolean requireInspection, @NotNull Boolean requireLot, @NotNull Boolean requireSerial,
            @NotNull @Min(0) @Max(36500) Integer minExpiryDays, @NotNull Boolean allowItemMix,
            @NotNull Boolean allowLotMix, @NotNull @Pattern(regexp = "PRIORITY|CONSOLIDATE") String putawayOrder,
            @NotNull @Min(1) @Max(999) Integer defaultPriority) {}

    record LocationWrite(@NotNull @Pattern(regexp = "DOCK|RECEIVING|STORAGE") String kind,
            @NotNull @Pattern(regexp = "ACTIVE|INACTIVE") String status,
            @Positive @Digits(integer = 18, fraction = 6) BigDecimal capacity,
            @Positive @Digits(integer = 18, fraction = 6) BigDecimal weightCapacityG,
            @Positive @Digits(integer = 24, fraction = 6) BigDecimal volumeCapacityMm3,
            @DecimalMin("-100") @DecimalMax("100") @Digits(integer = 3, fraction = 4) BigDecimal temperatureC,
            @NotNull Boolean hazmatAllowed, @NotNull @Min(1) @Max(999) Integer priority) {}

    private final OpsDatabase db;

    InboundPolicy(OpsDatabase db) {
        this.db = db;
    }

    Map<String, Object> current(Scope scope) {
        return db.optional("""
                SELECT * FROM config.receiving_policy WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                ORDER BY revision DESC LIMIT 1
                """, scope, Map.of());
    }

    Map<String, Object> required(Scope scope) {
        var active = current(scope);
        if (active == null) throw conflict("Configure a warehouse receiving policy first.");
        return active;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> read(long tenant, long warehouse) {
        var active = current(db.scope(tenant, warehouse, INBOUND_READ));
        if (active == null) throw new CatalogNotFound("Warehouse receiving policy");
        return present(active);
    }

    @Transactional
    public Map<String, Object> revise(long tenant, long warehouse, String revision, Write input) {
        var scope = db.scope(tenant, warehouse, POLICY_WRITE);
        db.lock(scope);
        var before = current(scope);
        long previousRevision = before == null ? 0 : number(before, "revision");
        match(revision, previousRevision);
        var after = db.insert("config.receiving_policy", scope, v("revision", previousRevision + 1,
                "over_receipt_percent", input.overReceiptPercent(), "under_receipt", input.underReceipt(),
                "require_asn", input.requireAsn(), "require_inspection", input.requireInspection(),
                "require_lot", input.requireLot(), "require_serial", input.requireSerial(),
                "min_expiry_days", input.minExpiryDays(), "allow_item_mix", input.allowItemMix(),
                "allow_lot_mix", input.allowLotMix(), "putaway_order", input.putawayOrder(),
                "default_priority", input.defaultPriority(), "actor_id", db.actor()));
        db.audit(before == null ? "CREATE" : "UPDATE", "receiving_policy", scope, before, after);
        return present(after);
    }

    Map<String, Object> location(Scope scope, long location) {
        return db.optional("""
                SELECT * FROM config.location_profile WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                  AND location_id = :location
                """, scope, v("location", location));
    }

    void requireLocation(Scope scope, long id, String kind) {
        var location = location(scope, id);
        if (location == null || !kind.equals(location.get("kind")) || !"ACTIVE".equals(location.get("status"))) {
            throw invalid("Choose an active " + kind.toLowerCase(java.util.Locale.ROOT) + " location in this warehouse.");
        }
    }

    @Transactional
    public Map<String, Object> location(long tenant, long warehouse, long location, String revision, LocationWrite input) {
        var scope = db.scope(tenant, warehouse, POLICY_WRITE);
        db.lock(scope);
        db.one("SELECT id FROM facility.location_master WHERE warehouse_id = :warehouse_id AND id = :location",
                scope, v("location", location), "Location in this warehouse");
        if ("ACTIVE".equals(input.status()) && db.count("""
                SELECT count(*) FROM task.execution_location WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND location_id=:location AND active
                """, scope, v("location", location))>0) throw conflict("The location is dedicated to outbound execution.");
        if ("STORAGE".equals(input.kind()) && input.capacity() == null) throw invalid("A storage location needs a unit capacity.");
        var before = location(scope, location);
        var changed = v("kind", input.kind(), "status", input.status(), "capacity", input.capacity(),
                "weight_capacity_g", input.weightCapacityG(), "volume_capacity_mm3", input.volumeCapacityMm3(),
                "temperature_c", input.temperatureC(), "hazmat_allowed", input.hazmatAllowed(), "priority", input.priority());
        Map<String, Object> after;
        if (before == null) {
            match(revision, 0);
            changed.put("location_id", location);
            after = db.insert("config.location_profile", scope, changed);
        } else {
            match(revision, number(before, "version"));
            if ("DOCK".equals(before.get("kind")) && (!"DOCK".equals(input.kind()) || !"ACTIVE".equals(input.status()))
                    && db.count("""
                        SELECT count(*) FROM inbound.dock_appointment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                          AND dock_location_id=:location AND status='ARRIVED'
                        """,scope,v("location",location))>0) {
                throw conflict("Release the occupied dock before deactivating or repurposing it.");
            }
            if (db.count("""
                    SELECT count(*) FROM putaway.putaway_assignment WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                      AND destination_location_id = :location AND active
                    """, scope, v("location", location)) > 0 || db.count("""
                    SELECT count(*) FROM inventory.movement_line WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                      AND destination_location_id=:location AND active
                    """, scope, v("location", location)) > 0 || db.count("""
                    SELECT count(*) FROM replenishment.request WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                      AND status='PLANNED' AND (source_location_id=:location OR destination_location_id=:location)
                    """, scope, v("location", location)) > 0) {
                throw conflict("Release active stock placement reservations before changing this location.");
            }
            var stock = db.one("""
                    SELECT COALESCE(sum(quantity), 0) AS quantity FROM inventory.inventory_balance
                    WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id AND location_id = :location
                    """, scope, v("location", location), "Stock totals");
            if (decimal(stock, "quantity").signum() > 0 && (!before.get("kind").equals(input.kind())
                    || !"ACTIVE".equals(input.status()) || input.capacity() != null
                    && input.capacity().compareTo(decimal(stock, "quantity")) < 0
                    || Boolean.TRUE.equals(before.get("hazmat_allowed")) && !input.hazmatAllowed()
                    || changedTemperature(input.temperatureC(), decimal(before, "temperature_c"))
                    || tightens(input.weightCapacityG(), decimal(before, "weight_capacity_g"))
                    || tightens(input.volumeCapacityMm3(), decimal(before, "volume_capacity_mm3")))) {
                throw conflict("Move existing stock before changing how this location can be used.");
            }
            after = db.revise("config.location_profile", scope, before, changed);
        }
        db.audit(before == null ? "CREATE" : "UPDATE", "location_profile", scope, before, after);
        return present(after);
    }

    private static boolean changedTemperature(BigDecimal next, BigDecimal before) {
        if (next == null || before == null) return next != before;
        return next.compareTo(before) != 0;
    }

    private static boolean tightens(BigDecimal next, BigDecimal before) {
        return next != null && (before == null || next.compareTo(before) < 0);
    }
}
