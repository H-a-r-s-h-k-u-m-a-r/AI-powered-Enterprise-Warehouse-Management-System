package com.warehouseos.master;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("local")
class MasterQualityService {
    record Finding(String code, String detail) {}
    record Report(String method, List<Finding> findings) {}

    private static final List<String> TIERS = List.of("EACH", "INNER", "CASE", "PALLET");
    private final MasterService master;
    private final MasterRepository records;

    MasterQualityService(MasterService master, MasterRepository records) {
        this.master = master;
        this.records = records;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report report(long tenant, long itemId, Long warehouseContext) {
        var item = master.get(MasterResource.ITEMS, MasterKey.tenant(tenant), itemId, warehouseContext);
        var itemKey = new MasterKey(tenant, itemId, null);
        var findings = new ArrayList<Finding>();
        var units = records.active(MasterResource.UOMS, itemKey).stream()
                .collect(Collectors.toMap(MasterRecord::id, MasterRecord::attributes));
        var packaging = byTier(records.active(MasterResource.PACKAGING, itemKey));
        var dimensions = byTier(records.active(MasterResource.DIMENSIONS, itemKey));

        var missingDimensions = TIERS.stream()
                .filter(tier -> (tier.equals("EACH") || packaging.containsKey(tier)) && !dimensions.containsKey(tier))
                .toList();
        if (!missingDimensions.isEmpty()) {
            findings.add(new Finding("MISSING_DIMENSIONS", "Add dimensions for " + String.join(", ", missingDimensions) + "."));
        }
        boolean badUnits = units.values().stream().anyMatch(unit -> unit.get("code").equals(item.attributes().get("baseUom"))
                || ((BigDecimal) unit.get("baseFactor")).signum() <= 0)
                || packaging.values().stream().anyMatch(pack -> pack.get("uomId") != null && !units.containsKey(pack.get("uomId")));
        if (badUnits) {
            findings.add(new Finding("INVALID_UOM_CONVERSION", "Review the base unit and active units referenced by packaging."));
        }
        if (!complete(packaging, units)) {
            findings.add(new Finding("INCOMPLETE_PACKAGING",
                    "Define EACH and check that the configured larger tiers are whole multiples of the smaller tiers."));
        }
        if (!records.exists(MasterResource.ASSIGNMENTS, new MasterKey(tenant, itemId, warehouseContext),
                Map.of("status", "ACTIVE"))) {
            findings.add(new Finding("MISSING_WAREHOUSE_CONFIGURATION", "Add an active warehouse configuration."));
        }
        return new Report("DETERMINISTIC", List.copyOf(findings));
    }

    private static Map<String, Map<String, Object>> byTier(List<MasterRecord> rows) {
        return rows.stream().collect(Collectors.toMap(row -> (String) row.attributes().get("kind"), MasterRecord::attributes));
    }

    private static boolean complete(Map<String, Map<String, Object>> packaging,
            Map<Long, Map<String, Object>> units) {
        if (!packaging.containsKey("EACH") || packaging.get("EACH").get("uomId") != null) return false;
        BigDecimal previous = BigDecimal.ONE;
        for (String tier : TIERS.subList(1, TIERS.size())) {
            if (!packaging.containsKey(tier)) continue;
            var unitId = (Long) packaging.get(tier).get("uomId");
            if (unitId == null || !units.containsKey(unitId)) return false;
            var current = (BigDecimal) units.get(unitId).get("baseFactor");
            if (current.compareTo(previous) <= 0 || current.remainder(previous).signum() != 0) return false;
            previous = current;
        }
        return true;
    }
}
