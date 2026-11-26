package com.warehouseos.inbound;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inventory.InventoryLedger;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.InboundOrders.*;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class ReceivingEngine {
    record Receipt(@NotBlank @Size(max = 80) String code, @NotNull @Positive Long poId, @Positive Long asnId,
            @Positive Long shipmentId, @NotNull @Positive Long receivingLocationId) {}
    record Scan(@NotNull @Positive Long poLineId, @Positive Long asnLineId,
            @NotBlank @Size(max = 80) String scan, @NotBlank @Size(max = 16) String uom,
            @NotNull @Positive @Digits(integer = 18, fraction = 6) BigDecimal quantity,
            @Size(max = 80) String lpnCode, @NotNull @Pattern(regexp = "CARTON|PALLET|LOOSE") String lpnKind,
            @Size(max = 80) String containerCode, @Size(max = 80) String lot, LocalDate expiry,
            @Size(max = 1000) List<@NotBlank @Size(max = 80) String> serials, @NotNull Boolean damaged) {}

    private static final String RECEIPT = "inbound.receipt";
    private final OpsDatabase db;
    private final InboundPolicy policy;
    private final InboundOrders orders;
    private final InventoryLedger stock;
    private final InboundQuality quality;

    ReceivingEngine(OpsDatabase db, InboundPolicy policy, InboundOrders orders, InventoryLedger stock, InboundQuality quality) {
        this.db = db;
        this.policy = policy;
        this.orders = orders;
        this.stock = stock;
        this.quality = quality;
    }

    @Transactional
    public Map<String, Object> open(long tenant, long warehouse, Receipt input) {
        var scope = writer(tenant, warehouse);
        var settings = policy.required(scope);
        if (enabled(settings, "require_asn") && input.asnId() == null) throw invalid("This warehouse requires an ASN.");
        var po = db.find("inbound.purchase_order", scope, input.poId());
        requireStatus(po, "OPEN", "PARTIAL");
        orders.supplier(scope, number(po, "supplier_id"));
        policy.requireLocation(scope, input.receivingLocationId(), "RECEIVING");
        if (input.asnId() != null) {
            var asn = db.find("inbound.asn", scope, input.asnId());
            requireStatus(asn, "OPEN", "PARTIAL");
            if (number(asn, "purchase_order_id") != input.poId()) throw invalid("This ASN does not belong to the purchase order.");
        }
        if (input.shipmentId() != null) {
            var shipment = db.find("inbound.inbound_shipment", scope, input.shipmentId());
            requireStatus(shipment, "ARRIVED");
            if (!java.util.Objects.equals(shipment.get("asn_id"), input.asnId())) {
                throw invalid("The shipment and receipt must reference the same ASN.");
            }
        }
        var receipt = db.insert(RECEIPT, scope, v("purchase_order_id", input.poId(), "asn_id", input.asnId(),
                "shipment_id", input.shipmentId(), "receiving_location_id", input.receivingLocationId(),
                "policy_id", number(settings, "id"), "code", code(input.code()), "status", "OPEN", "actor_id", db.actor()));
        history(scope, receipt);
        db.audit("OPEN", "receipt", scope, null, receipt);
        return present(receipt);
    }

    @Transactional
    public JsonNode scan(long tenant, long warehouse, long receipt, String key, Scan input) {
        var scope = writer(tenant, warehouse);
        return db.replay(scope, "RECEIVE_SCAN", key, v("receipt", receipt, "scan", input),
                () -> receive(scope, receipt, input));
    }

    private Map<String, Object> receive(Scope scope, long id, Scan input) {
        var receipt = db.find(RECEIPT, scope, id);
        requireStatus(receipt, "OPEN", "PARTIAL");
        var settings = db.find("config.receiving_policy", scope, number(receipt, "policy_id"));
        long poId = number(receipt, "purchase_order_id");
        var po = db.find("inbound.purchase_order", scope, poId);
        requireStatus(po, "OPEN", "PARTIAL");
        orders.supplier(scope, number(po, "supplier_id"));
        var ordered = orders.poLine(scope, poId, input.poLineId());
        long itemId = number(ordered, "item_id");
        var item = orders.item(scope, itemId);
        String evidence = input.scan().strip();
        validateScan(scope, item, evidence);
        String uom = code(input.uom());
        var factor = orders.factor(scope, item, uom);
        if (uom.equals(ordered.get("uom")) && factor.compareTo(decimal(ordered, "conversion")) != 0) {
            throw conflict("The ordered unit conversion changed after the purchase order was created.");
        }
        var quantity = base(input.quantity(), factor);
        var poReceived = decimal(ordered, "received_base").add(quantity);
        if (poReceived.compareTo(tolerance(ordered, po, settings)) > 0) throw conflict("Quantity exceeds the PO receiving tolerance.");
        var asnLine = validateAsn(scope, receipt, po, settings, input, uom, factor, quantity);
        var lotCode = trim(input.lot());
        validateTracking(item, settings, input, lotCode, quantity);
        Long lot = stock.lot(scope, itemId, lotCode == null ? null : code(lotCode), input.expiry());
        var serials = input.serials() == null ? List.<String>of() : input.serials().stream().map(InboundOrders::code).toList();
        if (new HashSet<>(serials).size() != serials.size()) throw invalid("Each serial must be unique.");
        long location = number(receipt, "receiving_location_id");
        policy.requireLocation(scope, location, "RECEIVING");
        if (receipt.get("shipment_id") != null) {
            requireStatus(db.find("inbound.inbound_shipment", scope, number(receipt, "shipment_id")), "ARRIVED");
        }
        var lpn = receiptLpn(scope, id, input.lpnCode(), input.lpnKind());
        String disposition = input.damaged() ? "BLOCKED" : enabled(settings, "require_inspection") ? "QUARANTINE" : "AVAILABLE";
        String hold = input.damaged() ? "DAMAGE" : disposition.equals("QUARANTINE") ? "INSPECTION" : null;
        var balance = stock.receive(scope, location, number(lpn, "lpn_id"), itemId, lot, quantity, serials, disposition, hold);
        var line = db.insert("inbound.receipt_line", scope, v("receipt_id", id, "receipt_lpn_id", number(lpn, "id"),
                "purchase_order_id", poId, "purchase_order_line_id", input.poLineId(), "asn_id", receipt.get("asn_id"),
                "asn_line_id", input.asnLineId(), "item_id", itemId, "balance_id", number(balance, "id"),
                "scanned_code", evidence, "uom", uom, "input_quantity", input.quantity(), "base_quantity", quantity,
                "disposition", disposition, "actor_id", db.actor()));
        updateTotals(scope, ordered, poReceived, asnLine, quantity, po, receipt);
        if (poReceived.compareTo(decimal(ordered, "ordered_base")) > 0
                || asnLine != null && decimal(asnLine, "received_base").add(quantity).compareTo(decimal(asnLine, "expected_base")) > 0) {
            exception(db, scope, id, number(line, "id"), "OVER_RECEIPT", "Quantity exceeded expected stock within the authorized tolerance.");
        }
        if (input.damaged()) exception(db, scope, id, number(line, "id"), "DAMAGE", "Received as damaged stock.");
        if ("QUARANTINE".equals(disposition)) quality.request(scope, id, number(line, "id"), number(balance, "id"));
        receiptStatus(scope, receipt, "PARTIAL");
        db.audit("RECEIVE", "receipt_line", scope, null, line);
        db.event("receipt.line.received", "receipt_line", scope, number(line, "id"), line);
        line.put("lpn_code", lpn.get("lpn_code"));
        return line;
    }

    private Map<String, Object> validateAsn(Scope scope, Map<String, Object> receipt,
            Map<String, Object> po, Map<String, Object> settings, Scan input, String uom, BigDecimal factor, BigDecimal quantity) {
        if (receipt.get("asn_id") == null) {
            if (input.asnLineId() != null || trim(input.containerCode()) != null) throw invalid("This receipt uses only a PO.");
            return null;
        }
        if (input.asnLineId() == null) throw invalid("Select an ASN line for an ASN receipt.");
        long id = number(receipt, "asn_id");
        requireStatus(db.find("inbound.asn", scope, id), "OPEN", "PARTIAL");
        var line = db.one("""
                SELECT line.*, carton.code AS carton_code, COALESCE(pallet.code, outer_pallet.code) AS pallet_code
                  FROM inbound.asn_line line LEFT JOIN inbound.asn_carton carton ON carton.id = line.carton_id
                  LEFT JOIN inbound.asn_pallet pallet ON pallet.id = line.pallet_id
                  LEFT JOIN inbound.asn_pallet outer_pallet ON outer_pallet.id = carton.pallet_id
                 WHERE line.tenant_id = :tenant_id AND line.warehouse_id = :warehouse_id AND line.asn_id = :id
                   AND line.purchase_order_line_id = :po_line AND line.id = :line
                """, scope, v("id", id, "po_line", input.poLineId(), "line", input.asnLineId()), "ASN line");
        if (uom.equals(line.get("uom")) && factor.compareTo(decimal(line, "conversion")) != 0) {
            throw conflict("The ASN unit conversion changed after it was planned.");
        }
        var ceiling = decimal(settings, "over_receipt_percent");
        if (po.get("tolerance_percent") != null) ceiling = ceiling.min(decimal(po, "tolerance_percent"));
        var maximum = decimal(line, "expected_base").multiply(BigDecimal.ONE.add(ceiling.movePointLeft(2)));
        if (decimal(line, "received_base").add(quantity).compareTo(maximum) > 0) throw conflict("Quantity exceeds the ASN line tolerance.");
        String label = switch (input.lpnKind()) {
            case "CARTON" -> (String) line.get("carton_code");
            case "PALLET" -> (String) line.get("pallet_code");
            default -> null;
        };
        if (line.get("carton_code") != null || line.get("pallet_code") != null) {
            if (label == null || trim(input.containerCode()) == null || !label.equals(code(input.containerCode()))) {
                throw invalid("Scan the assigned ASN carton or pallet.");
            }
        } else if (trim(input.containerCode()) != null) throw invalid("This ASN line has no assigned carton or pallet.");
        return line;
    }

    private void validateScan(Scope scope, Map<String, Object> item, String scan) {
        if (scan.equalsIgnoreCase((String) item.get("code"))) return;
        var match = db.optional("""
                SELECT id FROM master.item_barcode WHERE tenant_id = :tenant_id AND item_id = :item AND status = 'ACTIVE'
                  AND (upper(value) = upper(:scan) OR (:scan ~ '^[0-9]{8,14}$'
                        AND canonical_value = 'GTIN:' || lpad(:scan, 14, '0'))) FOR SHARE
                """, scope, v("item", number(item, "id"), "scan", scan));
        if (match == null) throw invalid("The scanned SKU or barcode does not match the expected item.");
    }

    private static void validateTracking(Map<String, Object> item, Map<String, Object> policy, Scan input,
            String lot, BigDecimal quantity) {
        boolean expiration = enabled(item, "expiration_required");
        boolean lotRequired = enabled(item, "lot_controlled") || enabled(policy, "require_lot") || expiration;
        if ((lotRequired || input.expiry() != null) && lot == null) throw invalid("A lot number is required.");
        if (expiration && input.expiry() == null) throw invalid("An expiration date is required.");
        var today = LocalDate.now(ZoneOffset.UTC);
        if (input.expiry() != null && input.expiry().isBefore(today.plusDays(Math.max(1, number(policy, "min_expiry_days"))))) {
            throw invalid("The lot expires before the warehouse minimum.");
        }
        if (input.expiry() != null && item.get("shelf_life_days") != null
                && input.expiry().isAfter(today.plusDays(number(item, "shelf_life_days")))) {
            throw invalid("The expiration date exceeds the item's maximum shelf life.");
        }
        boolean serialRequired = enabled(item, "serial_controlled") || enabled(policy, "require_serial");
        int count = input.serials() == null ? 0 : input.serials().size();
        if ((serialRequired || count > 0) && quantity.compareTo(BigDecimal.valueOf(count)) != 0) {
            throw invalid("Supply one serial per base unit.");
        }
    }

    private Map<String, Object> receiptLpn(Scope scope, long receipt, String requested, String kind) {
        String code = trim(requested) == null ? null : code(requested);
        if (code != null) {
            var existing = db.optional("""
                    SELECT link.*, lpn.kind, lpn.code AS lpn_code FROM inventory.inventory_lpn lpn
                    LEFT JOIN inbound.receipt_lpn link ON link.lpn_id = lpn.id
                    WHERE lpn.tenant_id = :tenant_id AND lpn.warehouse_id = :warehouse_id AND lpn.code = :code
                    """, scope, v("code", code));
            if (existing != null) {
                if (existing.get("receipt_id") == null || number(existing, "receipt_id") != receipt
                        || !kind.equals(existing.get("kind"))) throw conflict("That LPN is already registered.");
                if (db.count("""
                        SELECT count(*) FROM inventory.inventory_balance b JOIN inventory.lpn_detail d ON d.id = b.detail_id
                        JOIN inbound.receipt r ON r.id = :receipt
                        WHERE b.tenant_id = :tenant_id AND b.warehouse_id = :warehouse_id AND d.lpn_id = :lpn
                          AND b.location_id <> r.receiving_location_id
                        """, scope, v("receipt", receipt, "lpn", number(existing, "lpn_id"))) > 0) {
                    throw conflict("The LPN has already moved out of receiving.");
                }
                return existing;
            }
        }
        var lpn = stock.newLpn(scope, code, kind);
        var link = db.insert("inbound.receipt_lpn", scope, v("receipt_id", receipt, "lpn_id", number(lpn, "id"), "actor_id", db.actor()));
        db.audit("CREATE", "receipt_lpn", scope, null, link);
        link.put("lpn_code", lpn.get("code"));
        return link;
    }

    private void updateTotals(Scope scope, Map<String, Object> ordered, BigDecimal poReceived, Map<String, Object> asnLine,
            BigDecimal quantity, Map<String, Object> po, Map<String, Object> receipt) {
        var poLine = db.revise("inbound.purchase_order_line", scope, ordered, v("received_base", poReceived));
        db.audit("RECEIVE", "purchase_order_line", scope, ordered, poLine);
        refreshReference(scope, po, "purchase_order", "purchase_order_id", "ordered_base");
        if (asnLine != null) {
            var updated = db.revise("inbound.asn_line", scope, asnLine, v("received_base", decimal(asnLine, "received_base").add(quantity)));
            db.audit("RECEIVE", "asn_line", scope, asnLine, updated);
            refreshReference(scope, db.find("inbound.asn", scope, number(receipt, "asn_id")), "asn", "asn_id", "expected_base");
        }
    }

    private void refreshReference(Scope scope, Map<String, Object> before, String type, String parent, String expected) {
        long id = number(before, "id");
        long missing = db.count("SELECT count(*) FROM inbound." + type + "_line"
                + " WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id AND " + parent
                + " = :id AND received_base < " + expected, scope, v("id", id));
        String state = missing == 0 ? "RECEIVED" : "PARTIAL";
        var after = db.revise("inbound." + type, scope, before, v("status", state));
        db.audit(state, type, scope, before, after);
    }

    @Transactional
    public Map<String, Object> complete(long tenant, long warehouse, long id, String expected) {
        var scope = writer(tenant, warehouse);
        var receipt = db.find(RECEIPT, scope, id);
        match(expected, number(receipt, "version"));
        requireStatus(receipt, "PARTIAL");
        var settings = db.find("config.receiving_policy", scope, number(receipt, "policy_id"));
        var source = receipt.get("asn_id") == null
                ? db.find("inbound.purchase_order", scope, number(receipt, "purchase_order_id"))
                : db.find("inbound.asn", scope, number(receipt, "asn_id"));
        if (!"RECEIVED".equals(source.get("status"))) {
            if ("BLOCK".equals(settings.get("under_receipt"))) throw conflict("The warehouse policy blocks under-receipt completion.");
            exception(db, scope, id, null, "UNDER_RECEIPT", "The receipt was completed before all planned quantity arrived.");
        }
        var after = receiptStatus(scope, receipt, "COMPLETED");
        var confirmed = db.insert("inbound.receipt_confirmation", scope, v("receipt_id", id,
                "actor_id", db.actor(), "correlation_id", db.correlation()));
        db.event("receipt.completed", "receipt", scope, id, confirmed);
        return present(after);
    }

    private Map<String, Object> receiptStatus(Scope scope, Map<String, Object> before, String status) {
        var after = db.revise(RECEIPT, scope, before, v("status", status));
        if (!before.get("status").equals(status)) history(scope, after);
        db.audit(status, "receipt", scope, before, after);
        return after;
    }

    private void history(Scope scope, Map<String, Object> receipt) {
        db.insert("inbound.receipt_status_history", scope,
                v("receipt_id", number(receipt, "id"), "status", receipt.get("status"), "actor_id", db.actor()));
    }

    static void exception(OpsDatabase db, Scope scope, long receipt, Long line, String kind, String detail) {
        var saved = db.insert("inbound.receipt_exception", scope, v("receipt_id", receipt, "receipt_line_id", line,
                "kind", kind, "detail", detail, "status", "OPEN", "actor_id", db.actor()));
        db.audit("OPEN", "receipt_exception", scope, null, saved);
    }

    static boolean enabled(Map<String, Object> row, String flag) {
        return Boolean.TRUE.equals(row.get(flag));
    }

    private Scope writer(long tenant, long warehouse) {
        var scope = db.scope(tenant, warehouse, RECEIVE);
        db.lock(scope);
        return scope;
    }
}
