package com.warehouseos.execution;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import static com.warehouseos.execution.ExecutionData.*;
import static com.warehouseos.execution.PackingData.*;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class Cartonization {
    private final PackingData packing;
    private final ExecutionData data;

    record Type(@NotBlank @Size(max=60) String code,
                @NotNull @Positive @Digits(integer=12,fraction=6) BigDecimal lengthMm,
                @NotNull @Positive @Digits(integer=12,fraction=6) BigDecimal widthMm,
                @NotNull @Positive @Digits(integer=12,fraction=6) BigDecimal heightMm,
                @NotNull @PositiveOrZero @Digits(integer=12,fraction=6) BigDecimal tareG,
                @NotNull @Positive @Digits(integer=12,fraction=6) BigDecimal maxGrossG,
                @NotNull @Positive @DecimalMax("1.0") @Digits(integer=1,fraction=6) BigDecimal maxUtilization,
                @NotNull Boolean hazmatAllowed, @NotNull Boolean active) {}
    record Rule(@NotNull Boolean uprightOnly, @NotNull Boolean fragile, @Size(max=40) String hazardGroup) {}
    record Demand(@NotNull @Positive Long pickConfirmationId, @NotNull @Positive @Digits(integer=18,fraction=6) BigDecimal quantity,
                  @NotBlank @Pattern(regexp="EACH|CASE|PALLET") String packaging) {}
    record Preview(@NotNull @Positive Long sessionId, @NotEmpty @Size(max=100) List<@NotNull @Valid Demand> lines) {}
    record Dimensions(BigDecimal length, BigDecimal width, BigDecimal height) {
        BigDecimal volume() { return length.multiply(width).multiply(height); }
    }
    record Piece(long item, Dimensions dimensions, BigDecimal weight, BigDecimal count,
                 boolean upright, boolean fragile, boolean hazard, String hazardGroup, boolean integral) {}
    record Verdict(String reason, BigDecimal gross, BigDecimal volume, BigDecimal length) {}

    Cartonization(PackingData packing) {
        this.packing = packing;
        this.data = packing.data;
    }

    @Transactional
    public Map<String,Object> type(long tenant, long warehouse, String version, Type input) {
        var scope = data.lock(tenant, warehouse, CONFIGURE);
        if (input.maxGrossG().compareTo(input.tareG())<=0) throw invalid("Maximum gross weight must exceed tare.");
        String code = code(input.code());
        var before = data.db.optional("SELECT * FROM " + TYPE + " WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND code=:code",
                scope, v("code", code));
        match(version, before == null ? 0 : number(before, "version"));
        if (before != null && data.db.count("""
                SELECT count(*) FROM packing.carton WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND carton_type_id=:id
                """, scope, v("id", before.get("id")))>0) throw conflict("Create a new carton type code to retain the specification used by existing cartons.");
        var fields = v("length_mm", input.lengthMm(), "width_mm", input.widthMm(), "height_mm", input.heightMm(),
                "tare_g", input.tareG(), "max_gross_g", input.maxGrossG(), "max_utilization", input.maxUtilization(),
                "hazmat_allowed", input.hazmatAllowed(), "active", input.active());
        var after = before == null ? data.add(TYPE, scope, mergeCode(fields, code)) : data.db.revise(TYPE, scope, before, fields);
        data.db.audit("CONFIGURE", "carton_type", scope, before, after);
        return present(after);
    }

    @Transactional
    public Map<String,Object> rule(long tenant, long warehouse, long item, String version, Rule input) {
        var scope = data.lock(tenant, warehouse, CONFIGURE);
        data.db.one("SELECT id FROM master.item_master WHERE tenant_id=:tenant_id AND id=:id AND status='ACTIVE'",
                scope, v("id", item), "Active item");
        String table = "packing.item_rule";
        var before = data.db.optional("SELECT * FROM " + table + " WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND item_id=:item",
                scope, v("item", item));
        match(version, before == null ? 0 : number(before, "version"));
        var fields = v("upright_only", input.uprightOnly(), "fragile", input.fragile(),
                "hazard_group", input.hazardGroup()==null?null:code(input.hazardGroup()));
        Map<String,Object> after;
        if (before == null) {
            fields.put("item_id", item);
            after = data.add(table, scope, fields);
        } else {
            after = data.db.revise(table, scope, before, fields);
        }
        data.db.audit("CONFIGURE", "packing_item_rule", scope, before, after);
        return present(after);
    }

    @Transactional
    public Map<String,Object> preview(long tenant, long warehouse, Preview input) {
        var scope = data.lock(tenant, warehouse, PACK);
        var session = packing.session(scope, input.sessionId(), true);
        long order = number(session, "order_id");
        if (input.lines().stream().map(Demand::pickConfirmationId).distinct().count()!=input.lines().size()) {
            throw invalid("Select each pick confirmation once.");
        }
        var pieces = new ArrayList<Piece>();
        for (var line : input.lines()) {
            var picked = packing.picked(scope, line.pickConfirmationId(), order);
            if (line.quantity().compareTo(decimal(picked, "available"))>0) throw conflict("Demand exceeds the unpacked quantity.");
            pieces.add(piece(scope, picked, line.quantity(), line.packaging()));
        }
        var types = data.db.rows("""
                SELECT * FROM packing.carton_type WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND active
                ORDER BY length_mm*width_mm*height_mm,max_gross_g,code,id LIMIT 250
                """, scope, Map.of());
        Long recommended = null;
        var results = new ArrayList<Map<String,Object>>();
        for (var type : types) {
            var verdict = fit(type, pieces);
            if (recommended == null && "FIT".equals(verdict.reason())) recommended = number(type, "id");
            results.add(v("carton_type_id", type.get("id"), "type_version", type.get("version"), "verdict", verdict.reason(),
                    "gross_g", verdict.gross(), "volume_mm3", verdict.volume(), "required_length_mm", verdict.length()));
        }
        var plan = data.add("packing.cartonization_plan", scope, v("session_id", input.sessionId(), "recommended_type_id", recommended));
        long id = number(plan, "id");
        for (var line : input.lines()) data.add("packing.cartonization_line", scope, v("plan_id", id,
                "pick_confirmation_id", line.pickConfirmationId(), "quantity", line.quantity(), "packaging", line.packaging()));
        for (var result : results) {
            result.put("plan_id", id);
            data.add("packing.cartonization_candidate", scope, result);
        }
        data.db.audit("PLAN", "cartonization_plan", scope, null, plan);
        var response = present(plan);
        response.put("candidates", results.stream().map(com.warehouseos.inbound.OpsDatabase::present).toList());
        return response;
    }

    Piece piece(Scope scope, Map<String,Object> picked, BigDecimal quantity, String packaging) {
        long item = number(picked, "item_id");
        var rules = data.db.optional("""
                SELECT * FROM packing.item_rule WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND item_id=:item
                """, scope, v("item", item));
        var dimension = data.db.optional("""
                SELECT * FROM master.item_dimension WHERE tenant_id=:tenant_id AND item_id=:item AND kind=:kind AND status='ACTIVE'
                """, scope, v("item", item, "kind", packaging));
        BigDecimal factor = BigDecimal.ONE;
        if (!"EACH".equals(packaging)) {
            var uom = data.db.optional("""
                    SELECT u.base_factor FROM master.item_packaging p JOIN master.item_uom u ON u.id=p.uom_id
                    WHERE p.tenant_id=:tenant_id AND p.item_id=:item AND p.kind=:kind AND p.status='ACTIVE' AND u.status='ACTIVE'
                    """, scope, v("item", item, "kind", packaging));
            factor = uom == null ? null : decimal(uom, "base_factor");
        }
        var units = factor == null ? null : quantity.divideToIntegralValue(factor);
        return new Piece(item, dimension == null ? null : dimensions(dimension), dimension == null ? null : decimal(dimension, "weight_g"),
                units, flag(rules, "upright_only"), flag(rules, "fragile"), Boolean.TRUE.equals(picked.get("hazmat")),
                rules == null ? null : (String) rules.get("hazard_group"), factor == null || quantity.remainder(factor).signum()==0);
    }

    static Verdict fit(Map<String,Object> carton, List<Piece> pieces) {
        Dimensions inside = dimensions(carton);
        long hazard = pieces.stream().filter(Piece::hazard).count();
        if (hazard>0 && (!Boolean.TRUE.equals(carton.get("hazmat_allowed")) || hazard != pieces.size()
                || pieces.stream().anyMatch(p -> p.hazardGroup()==null)
                || pieces.stream().map(Piece::hazardGroup).distinct().count()!=1)) return rejected("HAZARD_COMPATIBILITY");
        if (pieces.stream().anyMatch(Piece::fragile) && pieces.stream().mapToLong(Piece::item).distinct().count()>1) {
            return rejected("FRAGILE_SEPARATION");
        }
        if (pieces.stream().anyMatch(piece -> !piece.integral())) return rejected("WHOLE_PACKAGES_REQUIRED");
        BigDecimal gross = decimal(carton, "tare_g"), volume = BigDecimal.ZERO, length = BigDecimal.ZERO;
        boolean missing = false;
        for (var part : pieces) {
            if (part.count()==null || part.dimensions()==null || part.weight()==null) {
                missing = true;
                continue;
            }
            var oriented = orientations(part).stream().filter(d -> d.width().compareTo(inside.width())<=0 && d.height().compareTo(inside.height())<=0)
                    .map(Dimensions::length).min(Comparator.naturalOrder()).orElse(null);
            if (oriented==null) return rejected("DIMENSION_FIT");
            length = length.add(oriented.multiply(part.count()));
            volume = volume.add(part.dimensions().volume().multiply(part.count()));
            gross = gross.add(part.weight().multiply(part.count()));
        }
        String reason = gross.compareTo(decimal(carton, "max_gross_g"))>0 ? "GROSS_WEIGHT"
                : length.compareTo(inside.length())>0 ? "DIMENSION_FIT"
                : volume.compareTo(inside.volume().multiply(decimal(carton, "max_utilization")))>0 ? "UTILIZATION"
                : missing ? "MISSING_ITEM_GEOMETRY" : "FIT";
        return new Verdict(reason, gross, volume, length);
    }

    private static List<Dimensions> orientations(Piece piece) {
        var d = Objects.requireNonNull(piece.dimensions());
        var swapped = new Dimensions(d.width(), d.length(), d.height());
        if (piece.upright()) return List.of(d, swapped);
        return List.of(d, swapped, new Dimensions(d.length(), d.height(), d.width()), new Dimensions(d.width(), d.height(), d.length()),
                new Dimensions(d.height(), d.length(), d.width()), new Dimensions(d.height(), d.width(), d.length()));
    }

    private static Dimensions dimensions(Map<String,Object> row) {
        return new Dimensions(decimal(row, "length_mm"), decimal(row, "width_mm"), decimal(row, "height_mm"));
    }

    private static boolean flag(Map<String,Object> row, String key) {
        return row != null && Boolean.TRUE.equals(row.get(key));
    }

    private static Verdict rejected(String reason) { return new Verdict(reason, null, null, null); }

    private static Map<String,Object> mergeCode(Map<String,Object> fields, String code) {
        fields.put("code", code);
        return fields;
    }
}
