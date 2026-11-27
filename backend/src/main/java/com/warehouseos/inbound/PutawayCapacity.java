package com.warehouseos.inbound;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import com.warehouseos.iam.Scope;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.inbound.ReceivingEngine.enabled;

@Component
@Profile("local")
class PutawayCapacity {
    record Candidate(long location, int priority, boolean existingItem, String reason,
            BigDecimal weight, BigDecimal volume) {}

    private final OpsDatabase db;

    PutawayCapacity(OpsDatabase db) {
        this.db = db;
    }

    List<Candidate> evaluate(Scope scope, Map<String, Object> balance, Map<String, Object> item,
            Map<String, Object> policy, Long strategy, Long ignoredReservation) {
        return evaluate(scope, balance, item, policy, strategy, ignoredReservation, null);
    }

    List<Candidate> evaluate(Scope scope, Map<String, Object> balance, Map<String, Object> item,
            Map<String, Object> policy, Long strategy, Long ignoredReservation, Long ignoredMovement) {
        return evaluate(scope, balance, item, policy, strategy, ignoredReservation, ignoredMovement, null);
    }

    List<Candidate> evaluate(Scope scope, Map<String, Object> balance, Map<String, Object> item,
            Map<String, Object> policy, Long strategy, Long ignoredReservation, Long ignoredMovement, Long ignoredReplenishment) {
        long itemId = number(balance, "item_id");
        var dims = db.optional("""
                SELECT length_mm, width_mm, height_mm, weight_g FROM master.item_dimension
                WHERE tenant_id = :tenant_id AND item_id = :item AND kind = 'EACH' AND status = 'ACTIVE' FOR SHARE
                """, scope, v("item", itemId));
        var quantity = decimal(balance, "quantity");
        BigDecimal weight = dims == null ? null : round(decimal(dims, "weight_g").multiply(quantity));
        BigDecimal volume = dims == null ? null : round(decimal(dims, "length_mm").multiply(decimal(dims, "width_mm"))
                .multiply(decimal(dims, "height_mm")).multiply(quantity));
        var restrictions = db.rows("""
                SELECT zone_id, min_temp_c, max_temp_c, hazmat_allowed FROM master.item_storage_rule
                WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id AND item_id = :item
                  AND status = 'ACTIVE'
                """, scope, v("item", itemId));
        var slots = db.rows("""
                WITH load AS (
                  SELECT b.location_id, d.item_id, d.lot_id, b.quantity,
                         b.quantity * m.weight_g AS weight,
                         b.quantity * m.length_mm * m.width_mm * m.height_mm AS volume
                    FROM inventory.inventory_balance b JOIN inventory.lpn_detail d ON d.id = b.detail_id
                    LEFT JOIN master.item_dimension m ON m.tenant_id = d.tenant_id AND m.item_id = d.item_id
                     AND m.kind = 'EACH' AND m.status = 'ACTIVE'
                   WHERE b.tenant_id = :tenant_id AND b.warehouse_id = :warehouse_id AND b.quantity > 0
                  UNION ALL
                  SELECT a.destination_location_id, d.item_id, d.lot_id, a.quantity,
                         a.reserved_weight_g, a.reserved_volume_mm3
                    FROM putaway.putaway_assignment a JOIN inventory.inventory_balance b ON b.id = a.balance_id
                    JOIN inventory.lpn_detail d ON d.id = b.detail_id
                   WHERE a.tenant_id = :tenant_id AND a.warehouse_id = :warehouse_id AND a.active
                     AND a.id IS DISTINCT FROM CAST(:ignore AS bigint)
                  UNION ALL
                  SELECT m.destination_location_id, d.item_id, d.lot_id, m.quantity,
                         m.reserved_weight_g, m.reserved_volume_mm3
                    FROM inventory.movement_line m JOIN inventory.inventory_balance b ON b.id = m.balance_id
                    JOIN inventory.lpn_detail d ON d.id = b.detail_id
                   WHERE m.tenant_id = :tenant_id AND m.warehouse_id = :warehouse_id AND m.active
                      AND m.id IS DISTINCT FROM CAST(:ignored_movement AS bigint)
                  UNION ALL
                  SELECT r.destination_location_id, d.item_id, d.lot_id, r.quantity,
                         r.reserved_weight_g, r.reserved_volume_mm3
                    FROM replenishment.request r JOIN inventory.inventory_balance b ON b.id = r.source_balance_id
                    JOIN inventory.lpn_detail d ON d.id = b.detail_id
                   WHERE r.tenant_id = :tenant_id AND r.warehouse_id = :warehouse_id AND r.status='PLANNED'
                      AND r.id IS DISTINCT FROM CAST(:ignored_replenishment AS bigint)
                ), totals AS (
                  SELECT location_id, sum(quantity) AS units, sum(weight) AS weight, sum(volume) AS volume,
                         bool_or(item_id = :item) AS same_item, bool_or(item_id <> :item) AS mixed_item,
                         bool_or(item_id = :item AND lot_id IS DISTINCT FROM CAST(:lot AS bigint)) AS mixed_lot,
                         bool_or(weight IS NULL) AS missing_weight, bool_or(volume IS NULL) AS missing_volume
                    FROM load GROUP BY location_id
                )
                SELECT p.*, loc.zone_id, rule.id AS zone_rule, COALESCE(rule.priority, p.priority) AS rank,
                       COALESCE(t.units, 0) AS units, COALESCE(t.weight, 0) AS weight, COALESCE(t.volume, 0) AS volume,
                       t.same_item, t.mixed_item, t.mixed_lot, t.missing_weight, t.missing_volume
                  FROM config.location_profile p JOIN facility.location_master loc ON loc.id = p.location_id
                  LEFT JOIN totals t ON t.location_id = p.location_id
                  LEFT JOIN putaway.putaway_rule rule ON rule.tenant_id = p.tenant_id AND rule.warehouse_id = p.warehouse_id
                    AND rule.zone_id = loc.zone_id AND rule.strategy_id = CAST(:strategy AS bigint) AND rule.status = 'ACTIVE'
                 WHERE p.tenant_id = :tenant_id AND p.warehouse_id = :warehouse_id AND p.kind = 'STORAGE'
                 ORDER BY rank, loc.code, loc.id
                """, scope, v("item", itemId, "lot", balance.get("lot_id"), "strategy", strategy, "ignore", ignoredReservation,
                        "ignored_movement", ignoredMovement, "ignored_replenishment", ignoredReplenishment));
        boolean zonesRequired = strategy != null && db.count("""
                SELECT count(*) FROM putaway.putaway_rule WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                  AND strategy_id = :strategy AND status = 'ACTIVE'
                """, scope, v("strategy", strategy)) > 0;
        return slots.stream().map(slot -> new Candidate(number(slot, "location_id"), (int) number(slot, "rank"),
                enabled(slot, "same_item"), check(slot, policy, item, restrictions, zonesRequired, quantity, weight, volume),
                slot.get("weight_capacity_g") == null ? null : weight,
                slot.get("volume_capacity_mm3") == null ? null : volume)).toList();
    }

    private String check(Map<String, Object> slot, Map<String, Object> policy, Map<String, Object> item,
            List<Map<String, Object>> rules, boolean zonesRequired, BigDecimal quantity, BigDecimal weight, BigDecimal volume) {
        if (!"ACTIVE".equals(slot.get("status"))) return "LOCATION_INACTIVE";
        if (zonesRequired && slot.get("zone_rule") == null) return "STRATEGY_ZONE";
        boolean hazmat = enabled(item, "hazmat");
        if (hazmat && !enabled(slot, "hazmat_allowed")) return "HAZMAT";
        var relevant = rules.stream().filter(rule -> rule.get("zone_id") == null
                || rule.get("zone_id").equals(slot.get("zone_id"))).toList();
        if (!rules.isEmpty() && relevant.isEmpty()) return "ITEM_STORAGE_ZONE";
        if (hazmat && relevant.stream().anyMatch(rule -> !enabled(rule, "hazmat_allowed"))) return "ITEM_HAZMAT_RULE";
        BigDecimal temperature = decimal(slot, "temperature_c");
        var temperatureRules = relevant.stream().filter(rule -> rule.get("min_temp_c") != null).toList();
        if (enabled(item, "temperature_controlled") && temperatureRules.isEmpty()) return "MISSING_TEMPERATURE_RULE";
        if (temperatureRules.stream().anyMatch(rule -> temperature == null
                || temperature.compareTo(decimal(rule, "min_temp_c")) < 0
                || temperature.compareTo(decimal(rule, "max_temp_c")) > 0)) return "TEMPERATURE";
        if (!enabled(policy, "allow_item_mix") && enabled(slot, "mixed_item")) return "ITEM_MIX";
        if (!enabled(policy, "allow_lot_mix") && enabled(slot, "mixed_lot")) return "LOT_MIX";
        if (decimal(slot, "units").add(quantity).compareTo(decimal(slot, "capacity")) > 0) return "UNIT_CAPACITY";
        if (slot.get("weight_capacity_g") != null) {
            if (weight == null || enabled(slot, "missing_weight")) return "MISSING_WEIGHT";
            if (decimal(slot, "weight").add(weight).compareTo(decimal(slot, "weight_capacity_g")) > 0) return "WEIGHT_CAPACITY";
        }
        if (slot.get("volume_capacity_mm3") != null) {
            if (volume == null || enabled(slot, "missing_volume")) return "MISSING_VOLUME";
            if (decimal(slot, "volume").add(volume).compareTo(decimal(slot, "volume_capacity_mm3")) > 0) return "VOLUME_CAPACITY";
        }
        return null;
    }

    private static BigDecimal round(BigDecimal value) {
        return value.setScale(6, RoundingMode.CEILING);
    }
}
