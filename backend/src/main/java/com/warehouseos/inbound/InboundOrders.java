package com.warehouseos.inbound;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class InboundOrders {
    record Schedule(@NotNull LocalDate date, @NotNull @Positive @Digits(integer = 18, fraction = 6) BigDecimal quantity) {}
    record Line(@NotNull @Positive Long itemId, @NotBlank @Size(max = 16) String uom,
            @NotNull @Positive @Digits(integer = 18, fraction = 6) BigDecimal quantity,
            @Size(max = 100) List<@NotNull @Valid Schedule> schedules) {}
    record Order(@NotBlank @Size(max = 80) String code, @Size(max = 120) String externalId,
            @NotNull @Positive Long supplierId, @NotNull LocalDate expectedDate,
            @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 4) BigDecimal tolerancePercent,
            @NotEmpty @Size(max = 200) List<@NotNull @Valid Line> lines) {}
    record OrderChange(@NotNull LocalDate expectedDate,
            @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 4) BigDecimal tolerancePercent,
            @Size(max = 200) List<@NotNull @Valid LineChange> lines) {}
    record LineChange(@NotNull @Positive Long lineId,
            @NotNull @Positive @Digits(integer = 18, fraction = 6) BigDecimal quantity) {}
    record Carton(@NotBlank @Size(max = 80) String code, @Size(max = 80) String pallet) {}
    record AsnLine(@NotNull @Positive Long poLineId, @NotBlank @Size(max = 16) String uom,
            @NotNull @Positive @Digits(integer = 18, fraction = 6) BigDecimal quantity,
            @Size(max = 80) String carton, @Size(max = 80) String pallet) {}
    record Asn(@NotBlank @Size(max = 80) String code, @Size(max = 120) String externalId, @NotNull @Positive Long poId,
            @NotNull @Positive Long supplierId, @NotBlank @Size(max = 100) String shipmentReference,
            @NotNull LocalDate expectedDate, @Size(max = 200) List<@NotBlank @Size(max = 80) String> pallets,
            @Size(max = 400) List<@NotNull @Valid Carton> cartons,
            @NotEmpty @Size(max = 400) List<@NotNull @Valid AsnLine> lines) {}

    private final OpsDatabase db;
    private final InboundPolicy policy;

    InboundOrders(OpsDatabase db, InboundPolicy policy) {
        this.db = db;
        this.policy = policy;
    }

    @Transactional
    public Map<String, Object> order(long tenant, long warehouse, Order input) {
        var scope = writer(tenant, warehouse);
        return present(createOrder(scope, input));
    }

    @Transactional
    public JsonNode importOrder(long tenant, long warehouse, String key, Order input) {
        if (trim(input.externalId()) == null) throw invalid("External ID is required for imports.");
        var scope = writer(tenant, warehouse);
        return db.replay(scope, "PURCHASE_ORDER_IMPORT", key, input, () -> createOrder(scope, input));
    }

    private Map<String, Object> createOrder(Scope scope, Order input) {
        supplier(scope, input.supplierId());
        var order = db.insert("inbound.purchase_order", scope, v("code", code(input.code()),
                "external_id", trim(input.externalId()), "supplier_id", input.supplierId(), "expected_date", input.expectedDate(),
                "tolerance_percent", input.tolerancePercent(), "status", "OPEN", "actor_id", db.actor()));
        long id = number(order, "id");
        int lineNumber = 0;
        for (var line : input.lines()) {
            var item = item(scope, line.itemId());
            String uom = code(line.uom());
            var factor = factor(scope, item, uom);
            var saved = db.insert("inbound.purchase_order_line", scope, v("purchase_order_id", id,
                    "line_number", ++lineNumber, "item_id", line.itemId(), "uom", uom, "ordered_quantity", line.quantity(),
                    "conversion", factor, "ordered_base", base(line.quantity(), factor)));
            db.audit("CREATE", "purchase_order_line", scope, null, saved);
            saveSchedules(scope, saved, line);
        }
        db.audit("CREATE", "purchase_order", scope, null, order);
        db.event("purchase_order.created", "purchase_order", scope, id, order);
        return order;
    }

    private void saveSchedules(Scope scope, Map<String, Object> line, Line input) {
        if (input.schedules() == null) return;
        var total = input.schedules().stream().map(Schedule::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.compareTo(input.quantity()) > 0) throw invalid("Delivery schedules exceed the ordered line quantity.");
        for (var schedule : input.schedules()) {
            var saved = db.insert("inbound.purchase_order_schedule", scope, v("purchase_order_line_id", number(line, "id"),
                    "delivery_date", schedule.date(), "quantity", schedule.quantity()));
            db.audit("CREATE", "purchase_order_schedule", scope, null, saved);
        }
    }

    @Transactional
    public Map<String, Object> modifyOrder(long tenant, long warehouse, long id, String expected, OrderChange input) {
        var scope = writer(tenant, warehouse);
        var before = db.find("inbound.purchase_order", scope, id);
        match(expected, number(before, "version"));
        requireStatus(before, "OPEN");
        if (db.count("""
                SELECT count(*) FROM inbound.asn WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                  AND purchase_order_id = :id AND status <> 'CANCELLED'
                """, scope, v("id", id)) > 0) throw conflict("Cancel open ASNs before editing this PO.");
        supplier(scope, number(before, "supplier_id"));
        var edited = new HashSet<Long>();
        for (var change : input.lines() == null ? List.<LineChange>of() : input.lines()) {
            if (!edited.add(change.lineId())) throw invalid("Supply each purchase order line at most once.");
            var line = poLine(scope, id, change.lineId());
            var minimum = db.one("""
                    SELECT COALESCE(sum(quantity), 0) AS scheduled
                    FROM inbound.purchase_order_schedule WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                      AND purchase_order_line_id = :id
                    """, scope, v("id", change.lineId()), "Scheduled quantity");
            if (change.quantity().compareTo(decimal(minimum, "scheduled")) < 0) {
                throw conflict("The edited quantity is smaller than existing delivery schedules.");
            }
            var item = item(scope, number(line, "item_id"));
            var factor = factor(scope, item, (String) line.get("uom"));
            var after = db.revise("inbound.purchase_order_line", scope, line,
                    v("ordered_quantity", change.quantity(), "conversion", factor, "ordered_base", base(change.quantity(), factor)));
            db.audit("UPDATE", "purchase_order_line", scope, line, after);
        }
        var after = db.revise("inbound.purchase_order", scope, before,
                v("expected_date", input.expectedDate(), "tolerance_percent", input.tolerancePercent()));
        db.audit("UPDATE", "purchase_order", scope, before, after);
        return present(after);
    }

    @Transactional
    public Map<String, Object> asn(long tenant, long warehouse, Asn input) {
        return present(createAsn(writer(tenant, warehouse), input));
    }

    @Transactional
    public JsonNode importAsn(long tenant, long warehouse, String key, Asn input) {
        if (trim(input.externalId()) == null) throw invalid("External ID is required for imports.");
        var scope = writer(tenant, warehouse);
        return db.replay(scope, "ASN_IMPORT", key, input, () -> createAsn(scope, input));
    }

    private Map<String, Object> createAsn(Scope scope, Asn input) {
        var po = db.find("inbound.purchase_order", scope, input.poId());
        requireStatus(po, "OPEN", "PARTIAL");
        if (number(po, "supplier_id") != input.supplierId()) throw invalid("The supplier must match the purchase order.");
        supplier(scope, input.supplierId());
        var asn = db.insert("inbound.asn", scope, v("purchase_order_id", input.poId(), "code", code(input.code()),
                "external_id", trim(input.externalId()), "shipment_reference", input.shipmentReference().strip(),
                "expected_date", input.expectedDate(), "status", "OPEN", "actor_id", db.actor()));
        long id = number(asn, "id");
        var pallets = new HashMap<String, Long>();
        for (String label : input.pallets() == null ? List.<String>of() : input.pallets()) {
            String code = code(label);
            var saved = db.insert("inbound.asn_pallet", scope, v("asn_id", id, "code", code));
            pallets.put(code, number(saved, "id"));
            db.audit("CREATE", "asn_pallet", scope, null, saved);
        }
        var cartons = new HashMap<String, Long>();
        for (var carton : input.cartons() == null ? List.<Carton>of() : input.cartons()) {
            String code = code(carton.code());
            var saved = db.insert("inbound.asn_carton", scope, v("asn_id", id, "code", code,
                    "pallet_id", container(carton.pallet(), pallets)));
            cartons.put(code, number(saved, "id"));
            db.audit("CREATE", "asn_carton", scope, null, saved);
        }
        int lineNumber = 0;
        var settings = policy.required(scope);
        for (var line : input.lines()) {
            var ordered = poLine(scope, input.poId(), line.poLineId());
            long itemId = number(ordered, "item_id");
            var item = item(scope, itemId);
            String uom = code(line.uom());
            var factor = factor(scope, item, uom);
            var expected = base(line.quantity(), factor);
            var planned = db.one("""
                    SELECT COALESCE(sum(greatest(line.expected_base, line.received_base)), 0) AS quantity
                      FROM inbound.asn_line line JOIN inbound.asn parent ON parent.id = line.asn_id
                     WHERE line.tenant_id = :tenant_id AND line.warehouse_id = :warehouse_id
                       AND line.purchase_order_line_id = :line AND parent.status <> 'CANCELLED'
                    """, scope, v("line", line.poLineId()), "ASN totals");
            if (decimal(planned, "quantity").add(expected).compareTo(tolerance(ordered, po, settings)) > 0) {
                throw conflict("ASN quantities exceed the purchase order tolerance.");
            }
            Long carton = container(line.carton(), cartons);
            Long pallet = container(line.pallet(), pallets);
            if (carton != null && pallet != null) throw invalid("Assign the line to a carton or a pallet.");
            var saved = db.insert("inbound.asn_line", scope, v("asn_id", id, "purchase_order_id", input.poId(),
                    "purchase_order_line_id", line.poLineId(), "line_number", ++lineNumber, "item_id", itemId,
                    "carton_id", carton, "pallet_id", pallet, "uom", uom, "conversion", factor,
                    "expected_quantity", line.quantity(), "expected_base", expected));
            db.audit("CREATE", "asn_line", scope, null, saved);
        }
        db.audit("CREATE", "asn", scope, null, asn);
        db.event("asn.created", "asn", scope, id, asn);
        return asn;
    }

    @Transactional
    public Map<String, Object> cancel(long tenant, long warehouse, long id, boolean order, String expected) {
        var scope = writer(tenant, warehouse);
        String table = order ? "inbound.purchase_order" : "inbound.asn";
        var before = db.find(table, scope, id);
        match(expected, number(before, "version"));
        requireStatus(before, "OPEN");
        if (order && db.count("""
                SELECT count(*) FROM inbound.asn WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                    AND purchase_order_id = :id AND status <> 'CANCELLED'
                """, scope, v("id", id)) > 0) throw conflict("Cancel open ASNs before cancelling the purchase order.");
        String reference = order ? "purchase_order_id" : "asn_id";
        if (db.count("SELECT count(*) FROM inbound.receipt WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id"
                + " AND " + reference + " = :id", scope, v("id", id)) > 0) {
            throw conflict("This record is already referenced by a receipt.");
        }
        if (!order && db.count("""
                SELECT count(*) FROM inbound.inbound_shipment WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                  AND asn_id = :id AND status <> 'CANCELLED'
                """, scope, v("id", id)) > 0) throw conflict("Cancel the linked shipment first.");
        var after = db.revise(table, scope, before, v("status", "CANCELLED"));
        db.audit("CANCEL", order ? "purchase_order" : "asn", scope, before, after);
        return present(after);
    }

    Map<String, Object> poLine(Scope scope, long po, long line) {
        return db.one("""
                SELECT * FROM inbound.purchase_order_line WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                    AND purchase_order_id = :po AND id = :line
                """, scope, v("po", po, "line", line), "Purchase order line");
    }

    Map<String, Object> item(Scope scope, long item) {
        var result = db.optional("""
                SELECT i.* FROM master.item_master i JOIN master.item_warehouse assignment
                  ON assignment.tenant_id = i.tenant_id AND assignment.item_id = i.id
                WHERE i.tenant_id = :tenant_id AND i.id = :id AND assignment.warehouse_id = :warehouse_id
                  AND i.status = 'ACTIVE' AND assignment.status = 'ACTIVE' FOR SHARE OF i, assignment
                """, scope, v("id", item));
        if (result == null) throw invalid("This item must be active and assigned to the warehouse.");
        return result;
    }

    void supplier(Scope scope, long supplier) {
        if (db.optional("""
                SELECT id FROM master.supplier_master WHERE tenant_id = :tenant_id AND id = :id
                  AND status = 'ACTIVE' FOR SHARE
                """, scope, v("id", supplier)) == null) throw invalid("Choose an active supplier in this tenant.");
    }

    BigDecimal factor(Scope scope, Map<String, Object> item, String uom) {
        if (uom.equals(item.get("base_uom"))) return BigDecimal.ONE;
        var unit = db.optional("""
                SELECT base_factor FROM master.item_uom WHERE tenant_id = :tenant_id AND item_id = :item
                  AND code = :code AND status = 'ACTIVE' FOR SHARE
                """, scope, v("item", number(item, "id"), "code", uom));
        if (unit == null) throw invalid("Choose an active unit of measure for this item.");
        return decimal(unit, "base_factor");
    }

    static BigDecimal tolerance(Map<String, Object> line, Map<String, Object> order, Map<String, Object> policy) {
        var ceiling = decimal(policy, "over_receipt_percent");
        if (order.get("tolerance_percent") != null) ceiling = ceiling.min(decimal(order, "tolerance_percent"));
        return decimal(line, "ordered_base").multiply(BigDecimal.ONE.add(ceiling.movePointLeft(2)));
    }

    static BigDecimal base(BigDecimal quantity, BigDecimal factor) {
        try {
            var base = quantity.multiply(factor).setScale(6, RoundingMode.UNNECESSARY);
            if (base.precision() > 24) throw invalid("Base quantity exceeds inventory precision.");
            return base;
        } catch (ArithmeticException exception) {
            throw invalid("The conversion must resolve to at most six fractional base units.");
        }
    }

    static void requireStatus(Map<String, Object> row, String... states) {
        if (!List.of(states).contains(row.get("status"))) throw conflict("This record is " + row.get("status") + ".");
    }

    static String code(String value) {
        String trimmed = trim(value);
        if (trimmed == null || !trimmed.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,79}")) {
            throw invalid("Use letters, digits or . _ : - in the code.");
        }
        return trimmed.toUpperCase(Locale.ROOT);
    }

    static String trim(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static Long container(String label, Map<String, Long> ids) {
        if (trim(label) == null) return null;
        var id = ids.get(code(label));
        if (id == null) throw invalid("The shipment line references an unknown pallet or carton.");
        return id;
    }

    private Scope writer(long tenant, long warehouse) {
        var scope = db.scope(tenant, warehouse, INBOUND_WRITE);
        db.lock(scope);
        return scope;
    }
}
