package com.warehouseos;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.List;
import java.util.UUID;

import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "WAREHOUSE_TEST_POSTGRES", matches = "true")
@EnabledIfEnvironmentVariable(named = "WAREHOUSE_TEST_ADMIN_TOKEN", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
class InboundAcceptanceTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.require(registry);
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    private final HttpClient http = HttpClient.newHttpClient();
    private final ArrayList<String> catalog = new ArrayList<>();
    private final ArrayList<Long> tenants = new ArrayList<>();
    private final String token = System.getenv("WAREHOUSE_TEST_ADMIN_TOKEN");

    record Fixture(String path, long tenant, long warehouse, long zone) {}
    record Product(long supplier, long item) {}

    @Test
    void versionsPoliciesAndEnforcesWarehouseAndLedgerBoundaries() throws Exception {
        var fixture = fixture();
        var created = policy(fixture, false);
        assertThat(created.headers().firstValue("ETag")).contains("\"1\"");
        var next = call("PUT", fixture.path + "/policy", policyInput(true), "\"1\"", null);
        assertThat(json(next, 200).getLong("revision")).isEqualTo(2);
        assertThat(call("PUT", fixture.path + "/policy", policyInput(true), "\"1\"", null).statusCode()).isEqualTo(412);
        assertThat(json(call("GET", fixture.path + "/policy", null, null, null), 200).getBoolean("require_inspection")).isTrue();
        var location = location(fixture, "RECEIVE", "RECEIVING", null);
        assertThat(json(call("GET", fixture.path + "/location-profiles", null, null, null), 200)
                .getJSONArray("items").getJSONObject(0).getString("location_id")).isEqualTo(Long.toString(location));
        assertThat(json(call("GET", fixture.path + "/inventory-balances", null, null, null), 200)
                .getLong("totalElements")).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT NOT has_table_privilege(current_user, 'inventory.inventory_transaction', 'UPDATE')
                   AND NOT has_table_privilege(current_user, 'inventory.inventory_transaction', 'DELETE')
                   AND NOT has_table_privilege(current_user, 'event.outbox_event', 'DELETE')
                """, Boolean.class)).isTrue();
        var other = fixture();
        assertThat(call("GET", path(other.tenant, fixture.warehouse) + "/policy", null, null, null)
                .statusCode()).isEqualTo(404);
        assertThat(call("PUT", other.path + "/location-profiles/" + location,
                Map.of("kind", "STORAGE", "status", "ACTIVE", "capacity", "500", "hazmatAllowed", false, "priority", 1),
                "\"0\"", null).statusCode()).isEqualTo(404);
    }

    @Test
    void plansPurchaseOrdersAndIdempotentlyImportsAsns() throws Exception {
        var fixture = fixture();
        policy(fixture, false);
        var product = product(fixture, false, false);
        var wrongUnit = order(product, "OTHER", "wrong", "BAD", "5");
        assertThat(call("POST", fixture.path + "/purchase-orders", wrongUnit, null, null).statusCode()).isEqualTo(400);
        var order = order(product, "A001", "EXT01", "CS", "5");
        var imported = json(call("POST", fixture.path + "/purchase-orders/import", order, null, "import-001"), 200);
        var again = json(call("POST", fixture.path + "/purchase-orders/import", order, null, "import-001"), 200);
        assertThat(again.getString("id")).isEqualTo(imported.getString("id"));
        assertThat(call("POST", fixture.path + "/purchase-orders/import", order, null, "import-002").statusCode()).isEqualTo(409);
        long line = first(fixture, "purchase-order-lines").getLong("id");
        assertThat(first(fixture, "purchase-order-lines").getString("ordered_base")).isEqualTo("60");
        var changed = json(call("PUT", fixture.path + "/purchase-orders/" + imported.getString("id"),
                Map.of("expectedDate", "2027-04-04", "lines", List.of(Map.of("lineId", line, "quantity", "4"))),
                "\"0\"", null), 200);
        assertThat(changed.getString("version")).isEqualTo("1");
        assertThat(first(fixture, "purchase-order-lines").getString("ordered_base")).isEqualTo("48");
        var asn = asn(imported.getLong("id"), line, product.supplier, "ASN1", "SN1", "2");
        var preview = json(call("POST", fixture.path + "/asns/import", asn, null, "asn-001"), 200);
        assertThat(json(call("POST", fixture.path + "/asns/import", asn, null, "asn-001"), 200).getString("id"))
                .isEqualTo(preview.getString("id"));
        assertThat(call("POST", fixture.path + "/asns/import", asn, null, "asn-002").statusCode()).isEqualTo(409);
        assertThat(first(fixture, "asn-lines").getString("expected_base")).isEqualTo("24");
        assertThat(first(fixture, "asn-cartons").getString("code")).isEqualTo("CARTON");
        assertThat(call("POST", fixture.path + "/purchase-orders/" + imported.getString("id") + "/cancel",
                null, "\"1\"", null).statusCode()).isEqualTo(409);
        json(call("POST", fixture.path + "/asns/" + preview.getString("id") + "/cancel", null, "\"0\"", null), 200);
        assertThat(json(call("POST", fixture.path + "/purchase-orders/" + imported.getString("id") + "/cancel",
                null, "\"1\"", null), 200).getString("status")).isEqualTo("CANCELLED");
    }

    @Test
    void rejectsDockConflictsAndRecordsShipmentArrival() throws Exception {
        var fixture = fixture();
        long dock = location(fixture, "DOCK1", "DOCK", null);
        long receiving = location(fixture, "RECEIVE", "RECEIVING", null);
        var appointment = Map.of("dockLocationId", dock, "trailerReference", "TRAILER-101",
                "startsAt", "2027-04-01T08:00:00Z", "endsAt", "2027-04-01T10:00:00Z");
        long id = json(call("POST", fixture.path + "/appointments", appointment, null, null), 201).getLong("id");
        assertThat(call("POST", fixture.path + "/appointments", appointment, null, null).statusCode()).isEqualTo(409);
        long shipment = json(call("POST", fixture.path + "/shipments",
                Map.of("code", "SHIP01", "appointmentId", id, "trailerReference", "TRAILER-101"), null, null), 201).getLong("id");
        assertThat(call("POST", fixture.path + "/shipments/" + shipment + "/arrive",
                Map.of("dockLocationId", receiving), "\"0\"", null).statusCode()).isEqualTo(400);
        var arrived = json(call("POST", fixture.path + "/shipments/" + shipment + "/arrive",
                Map.of("dockLocationId", dock), "\"0\"", null), 200);
        assertThat(arrived.getString("status")).isEqualTo("ARRIVED");
        long second = json(call("POST", fixture.path + "/shipments",
                Map.of("code", "SHIP02", "trailerReference", "TRAILER-102"), null, null), 201).getLong("id");
        assertThat(call("POST", fixture.path + "/shipments/" + second + "/arrive",
                Map.of("dockLocationId", dock), "\"0\"", null).statusCode()).isEqualTo(409);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM event.outbox_event WHERE event_type = 'inbound_shipment.arrived' AND aggregate_id = ?
                """, Long.class, shipment)).isEqualTo(1);
        json(call("POST", fixture.path + "/shipments/" + shipment + "/complete", null, "\"1\"", null), 200);
        assertThat(first(fixture, "appointments").getString("status")).isEqualTo("COMPLETED");
    }

    @Test
    void commitsOneReceiptForConcurrentRetriesAndRejectsOverReceipt() throws Exception {
        var fixture = fixture();
        policy(fixture, false);
        long receiving = location(fixture, "RECEIVE", "RECEIVING", null);
        var product = product(fixture, false, false);
        long order = createOrder(fixture, product, "2");
        long line = first(fixture, "purchase-order-lines").getLong("id");
        String receipt = openReceipt(fixture, order, null, receiving, "R1");
        var scan = scan(line, "1", "EA", false);
        assertThat(call("POST", receipt + "/scan", scan, null, null).statusCode()).isEqualTo(400);
        var wrongScan = new java.util.HashMap<String, Object>(scan);
        wrongScan.put("scan", "INVALID");
        assertThat(call("POST", receipt + "/scan", wrongScan, null, "invalid").statusCode()).isEqualTo(400);
        wrongScan.put("scan", "SCAN-01");
        wrongScan.put("uom", "BAD");
        assertThat(call("POST", receipt + "/scan", wrongScan, null, "invalid-uom").statusCode()).isEqualTo(400);
        try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var left = threads.submit(() -> call("POST", receipt + "/scan", scan, null, "same-key"));
            var right = threads.submit(() -> call("POST", receipt + "/scan", scan, null, "same-key"));
            assertThat(json(left.get(), 200).getString("id")).isEqualTo(json(right.get(), 200).getString("id"));
            var one = threads.submit(() -> call("POST", receipt + "/scan", scan, null, "new-key-1"));
            var two = threads.submit(() -> call("POST", receipt + "/scan", scan, null, "new-key-2"));
            assertThat(List.of(one.get().statusCode(), two.get().statusCode())).containsExactlyInAnyOrder(200, 409);
        }
        assertThat(first(fixture, "purchase-order-lines").getString("received_base")).isEqualTo("2");
        assertThat(jdbc.queryForObject("""
                SELECT sum(quantity) FROM inventory.inventory_balance WHERE tenant_id = ? AND warehouse_id = ?
                """, java.math.BigDecimal.class, fixture.tenant, fixture.warehouse)).isEqualByComparingTo("2");
        assertThat(first(fixture, "inventory-balances").getBoolean("allocation_eligible")).isFalse();
        json(call("POST", receipt + "/complete", null, "\"2\"", null), 200);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM event.outbox_event WHERE tenant_id = ? AND warehouse_id = ?
                    AND event_type = 'receipt.completed'
                """, Long.class, fixture.tenant, fixture.warehouse)).isEqualTo(1);
    }

    @Test
    void recordsAsnCartonLotSerialAndPartialDiscrepancies() throws Exception {
        var fixture = fixture();
        policy(fixture, false);
        long receiving = location(fixture, "RECEIVE", "RECEIVING", null);
        var product = product(fixture, true, true);
        long order = createOrder(fixture, product, "24");
        long line = first(fixture, "purchase-order-lines").getLong("id");
        long asn = json(call("POST", fixture.path + "/asns", asn(order, line, product.supplier, "SHIP", "ASN", "2"),
                null, null), 201).getLong("id");
        long asnLine = first(fixture, "asn-lines").getLong("id");
        String receipt = openReceipt(fixture, order, asn, receiving, "R1");
        var scan = scan(line, "1", "EA", true);
        scan.put("asnLineId", asnLine);
        scan.put("lpnKind", "CARTON");
        scan.put("containerCode", "CARTON");
        scan.put("lpnCode", "TEST-CARTON");
        assertThat(call("POST", receipt + "/scan", scan, null, "missing-lot").statusCode()).isEqualTo(400);
        scan.put("lot", "BATCH");
        scan.put("serials", List.of("UNIT-1"));
        scan.put("expiry", java.time.LocalDate.now().toString());
        assertThat(call("POST", receipt + "/scan", scan, null, "expired").statusCode()).isEqualTo(400);
        scan.put("expiry", java.time.LocalDate.now().plusDays(30).toString());
        var accepted = json(call("POST", receipt + "/scan", scan, null, "valid-carton"), 200);
        assertThat(accepted.getString("disposition")).isEqualTo("BLOCKED");
        assertThat(accepted.getString("lpn_code")).isEqualTo("TEST-CARTON");
        assertThat(call("POST", receipt + "/scan", scan, null, "duplicate-serial").statusCode()).isEqualTo(409);
        String different = openReceipt(fixture, order, asn, receiving, "R2");
        scan.put("serials", List.of("UNIT-2"));
        assertThat(call("POST", different + "/scan", scan, null, "duplicate-lpn").statusCode()).isEqualTo(409);
        json(call("POST", receipt + "/complete", null, "\"1\"", null), 200);
        assertThat(first(fixture, "receipt-exceptions").getString("kind")).isEqualTo("UNDER_RECEIPT");
        assertThat(first(fixture, "inventory-balances").getString("lot_code")).isEqualTo("BATCH");
        assertThat(first(fixture, "asns").getString("status")).isEqualTo("PARTIAL");
    }

    @Test
    void quarantinesInspectedStockAndRecordsPassedAndFailedDecisions() throws Exception {
        var fixture = fixture();
        policy(fixture, true);
        long receiving = location(fixture, "RECEIVE", "RECEIVING", null);
        var product = product(fixture, false, false);
        long po = createOrder(fixture, product, "2");
        long line = first(fixture, "purchase-order-lines").getLong("id");
        String receipt = openReceipt(fixture, po, null, receiving, "QUALITY");
        var scan = scan(line, "1", "EA", false);
        var firstScan = json(call("POST", receipt + "/scan", scan, null, "inbound-a"), 200);
        assertThat(firstScan.getString("disposition")).isEqualTo("QUARANTINE");
        assertThat(first(fixture, "inventory-balances").getBoolean("allocation_eligible")).isFalse();
        long inspection = first(fixture, "inspections").getLong("id");
        json(call("POST", fixture.path + "/inspections/" + inspection + "/resolve",
                Map.of("outcome", "PASSED", "notes", "Seal and count verified"), "\"0\"", null), 200);
        assertThat(first(fixture, "inventory-balances").getString("status")).isEqualTo("AVAILABLE");
        json(call("POST", receipt + "/scan", scan, null, "inbound-b"), 200);
        long failed = first(fixture, "inspections").getLong("id");
        json(call("POST", fixture.path + "/inspections/" + failed + "/resolve",
                Map.of("outcome", "FAILED", "notes", "Crushed carton"), "\"0\"", null), 200);
        assertThat(first(fixture, "inventory-balances").getString("status")).isEqualTo("BLOCKED");
        assertThat(first(fixture, "inventory-balances").getBoolean("allocation_eligible")).isFalse();
        var exception = first(fixture, "receipt-exceptions");
        assertThat(exception.getString("kind")).isEqualTo("INSPECTION_FAILED");
        assertThat(json(call("POST", fixture.path + "/receipt-exceptions/" + exception.getString("id") + "/resolve",
                Map.of("notes", "Supplier notified"), "\"0\"", null), 200).getString("status")).isEqualTo("RESOLVED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM event.outbox_event WHERE tenant_id = ? AND warehouse_id = ?
                  AND event_type = 'quality.inspection.completed'
                """, Long.class, fixture.tenant, fixture.warehouse)).isEqualTo(2);
    }

    @Test
    void reservesCapacityAcrossConcurrentTasksAndConservesStockOnConfirmation() throws Exception {
        var fixture = fixture();
        policy(fixture, false);
        long receiving = location(fixture, "RECEIVE", "RECEIVING", null);
        long slot = location(fixture, "BAY01", "STORAGE", "10");
        long small = location(fixture, "BAY02", "STORAGE", "10");
        var layout = new java.util.HashMap<String, Object>(Map.of("kind", "STORAGE", "status", "ACTIVE", "capacity", "10",
                "hazmatAllowed", false, "priority", 1, "weightCapacityG", "4", "volumeCapacityMm3", "100"));
        json(call("PUT", fixture.path + "/location-profiles/" + slot, layout, "\"0\"", null), 200);
        layout.put("volumeCapacityMm3", "10");
        json(call("PUT", fixture.path + "/location-profiles/" + small, layout, "\"0\"", null), 200);
        var product = product(fixture, false, false);
        master("/api/v1/master/tenants/" + fixture.tenant + "/items/" + product.item + "/dimensions",
                Map.of("kind", "EACH", "lengthMm", "2", "widthMm", "3", "heightMm", "4", "weightG", "3"));
        json(call("POST", fixture.path + "/putaway-strategies", Map.of("code", "LOCAL", "ordering", "CONSOLIDATE",
                "rules", List.of(Map.of("zoneId", fixture.zone, "priority", 5))), null, null), 201);
        long po = createOrder(fixture, product, "2");
        long line = first(fixture, "purchase-order-lines").getLong("id");
        String receipt = openReceipt(fixture, po, null, receiving, "CAPACITY");
        var scan = scan(line, "1", "EA", false);
        scan.put("lpnCode", "LPN-A");
        long one = json(call("POST", receipt + "/scan", scan, null, "one"), 200).getLong("balance_id");
        scan.put("lpnCode", "LPN-B");
        long two = json(call("POST", receipt + "/scan", scan, null, "two"), 200).getLong("balance_id");
        String plans = fixture.path + "/putaway-requests";
        JSONObject plannedOne;
        JSONObject plannedTwo;
        try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first = threads.submit(() -> call("POST", plans, Map.of("balanceId", one), null, null));
            var second = threads.submit(() -> call("POST", plans, Map.of("balanceId", two), null, null));
            plannedOne = json(first.get(), 200);
            plannedTwo = json(second.get(), 200);
        }
        assertThat(List.of(plannedOne.getString("status"), plannedTwo.getString("status")))
                .containsExactlyInAnyOrder("ASSIGNED", "NO_LOCATION");
        var assigned = plannedOne.has("task_id") ? plannedOne : plannedTwo;
        var waiting = plannedOne.has("task_id") ? plannedTwo : plannedOne;
        assertThat(assigned.getLong("destination_location_id")).isEqualTo(slot);
        assertThat(jdbc.queryForList("""
                SELECT reason FROM putaway.putaway_candidate WHERE tenant_id = ? AND warehouse_id = ? AND NOT eligible
                """, String.class, fixture.tenant, fixture.warehouse)).contains("WEIGHT_CAPACITY", "VOLUME_CAPACITY");
        String tasks = fixture.path + "/putaway-tasks";
        json(call("POST", tasks + "/" + assigned.getLong("task_id") + "/exception",
                Map.of("notes", "Operator is rerouting this carton"), "\"0\"", null), 200);
        var replanned = json(call("POST", plans, Map.of("balanceId", waiting.getLong("balance_id")), null, null), 200);
        assertThat(replanned.getString("status")).isEqualTo("ASSIGNED");
        String task = tasks + "/" + replanned.getLong("task_id");
        json(call("POST", task + "/assign", null, "\"0\"", null), 200);
        json(call("POST", task + "/start", null, "\"1\"", null), 200);
        assertThat(call("POST", task + "/confirm", Map.of("lpn", "WRONG", "destination", "BAY01"),
                "\"2\"", null).statusCode()).isEqualTo(400);
        String label = waiting.getLong("balance_id") == one ? "LPN-A" : "LPN-B";
        assertThat(json(call("POST", task + "/confirm", Map.of("lpn", label, "destination", "BAY01"),
                "\"2\"", null), 200).getString("status")).isEqualTo("COMPLETED");
        assertThat(call("POST", task + "/confirm", Map.of("lpn", label, "destination", "BAY01"),
                "\"2\"", null).statusCode()).isEqualTo(412);
        assertThat(jdbc.queryForObject("""
                SELECT sum(quantity) FROM inventory.inventory_balance WHERE tenant_id = ? AND warehouse_id = ?
                """, java.math.BigDecimal.class, fixture.tenant, fixture.warehouse)).isEqualByComparingTo("2");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM inventory.inventory_transaction WHERE tenant_id = ? AND warehouse_id = ? AND action = 'MOVE'
                """, Long.class, fixture.tenant, fixture.warehouse)).isEqualTo(1);
        var balances = json(call("GET", fixture.path + "/inventory-balances?q=" + label, null, null, null), 200);
        assertThat(balances.getJSONArray("items").getJSONObject(0).getBoolean("allocation_eligible")).isTrue();
    }

    @Test
    void reportsDeterministicWarehouseDiagnosticsAndDetectsMissingConfirmation() throws Exception {
        var fixture = fixture();
        policy(fixture, true);
        long receiving = location(fixture, "RECEIVE", "RECEIVING", null);
        var product = product(fixture, false, false);
        long po = createOrder(fixture, product, "30");
        long line = first(fixture, "purchase-order-lines").getLong("id");
        var overdue = new java.util.HashMap<String, Object>(asn(po, line, product.supplier, "LATE", "LATE_EXT", "2"));
        overdue.put("expectedDate", java.time.LocalDate.now().minusDays(2).toString());
        json(call("POST", fixture.path + "/asns", overdue, null, null), 201);
        String receipt = openReceipt(fixture, po, null, receiving, "DIAG");
        long rowId = Long.parseLong(receipt.substring(receipt.lastIndexOf('/') + 1));
        jdbc.update("UPDATE inbound.receipt SET created_at = created_at - interval '3 minutes' WHERE id = ?", rowId);
        assertThat(diagnostics(fixture)).contains("MISSING_ASN_RECEIPT", "STUCK_RECEIVING");
        var received = json(call("POST", receipt + "/scan", scan(line, "1", "EA", false), null, "diag"), 200);
        assertThat(diagnostics(fixture)).contains("QUARANTINED_INVENTORY").doesNotContain("STUCK_RECEIVING");
        long inspection = first(fixture, "inspections").getLong("id");
        json(call("POST", fixture.path + "/inspections/" + inspection + "/resolve",
                Map.of("outcome", "PASSED", "notes", "Verified"), "\"0\"", null), 200);
        assertThat(diagnostics(fixture)).contains("MISSING_PUTAWAY_TASK").doesNotContain("QUARANTINED_INVENTORY");
        json(call("POST", fixture.path + "/putaway-requests", Map.of("balanceId", received.getLong("balance_id")),
                null, null), 200);
        assertThat(diagnostics(fixture)).contains("NO_ELIGIBLE_LOCATION");
        json(call("POST", receipt + "/complete", null, "\"1\"", null), 200);
        assertThat(diagnostics(fixture)).contains("RECEIVING_QUANTITY_DISCREPANCY").doesNotContain("MISSING_RECEIPT_CONFIRMATION");
        try (var owner = DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"),
                System.getenv("WAREHOUSE_MIGRATION_USER"), System.getenv("WAREHOUSE_MIGRATION_PASSWORD"));
                var fault = owner.prepareStatement("""
                        DELETE FROM event.outbox_event WHERE tenant_id = ? AND warehouse_id = ?
                          AND aggregate_id = ? AND event_type = 'receipt.completed'
                        """)) {
            assertThat(owner.getCatalog()).isEqualTo("warehouse_os_test");
            fault.setLong(1, fixture.tenant);
            fault.setLong(2, fixture.warehouse);
            fault.setLong(3, rowId);
            assertThat(fault.executeUpdate()).isEqualTo(1);
        }
        assertThat(diagnostics(fixture)).contains("MISSING_RECEIPT_CONFIRMATION");
        var other = fixture();
        assertThat(diagnostics(other)).isEqualTo("[]");
    }

    String diagnostics(Fixture fixture) throws Exception {
        return json(call("GET", fixture.path + "/diagnostics?idleMinutes=1", null, null, null), 200)
                .getJSONArray("items").toString();
    }

    long createOrder(Fixture fixture, Product product, String quantity) throws Exception {
        return json(call("POST", fixture.path + "/purchase-orders", order(product, "PO", "EXTERNAL", "EA", quantity),
                null, null), 201).getLong("id");
    }

    String openReceipt(Fixture fixture, long order, Long asn, long receiving, String code) throws Exception {
        var body = new java.util.HashMap<String, Object>(Map.of("poId", order, "receivingLocationId", receiving, "code", code));
        if (asn != null) body.put("asnId", asn);
        long receipt = json(call("POST", fixture.path + "/receipts", body, null, null), 201).getLong("id");
        return fixture.path + "/receipts/" + receipt;
    }

    java.util.HashMap<String, Object> scan(long line, String quantity, String unit, boolean damaged) {
        return new java.util.HashMap<>(Map.of("poLineId", line, "scan", "SCAN-01", "uom", unit,
                "quantity", quantity, "lpnKind", "LOOSE", "damaged", damaged));
    }

    Product product(Fixture fixture, boolean lot, boolean serial) throws Exception {
        String root = "/api/v1/master/tenants/" + fixture.tenant;
        long supplier = master(root + "/suppliers", Map.of("code", "SUPPLY", "name", "Supplier"));
        long item = master(root + "/items", Map.of("code", "PRODUCT", "name", "Product", "baseUom", "EA",
                "lotControlled", lot, "serialControlled", serial, "expirationRequired", false,
                "hazmat", false, "temperatureControlled", false, "conveyable", true));
        master(root + "/items/" + item + "/uoms", Map.of("code", "CS", "name", "Case", "baseFactor", "12"));
        master(root + "/items/" + item + "/barcodes", Map.of("kind", "OTHER", "value", "SCAN-01"));
        master(root + "/items/" + item + "/warehouses/" + fixture.warehouse + "/assignments",
                Map.of("pickMode", "EACH", "replenishmentEnabled", false));
        return new Product(supplier, item);
    }

    long master(String path, Map<String, ?> fields) throws Exception {
        return json(call("POST", path, Map.of("status", "ACTIVE", "attributes", fields), null, null), 201).getLong("id");
    }

    Map<String, ?> order(Product product, String code, String external, String uom, String qty) {
        return Map.of("code", code, "externalId", external, "supplierId", product.supplier,
                "expectedDate", "2027-04-01", "lines", List.of(Map.of("itemId", product.item, "uom", uom, "quantity", qty,
                        "schedules", List.of(Map.of("date", "2027-04-01", "quantity", "1")))));
    }

    Map<String, ?> asn(long order, long line, long supplier, String code, String external, String qty) {
        return Map.of("code", code, "externalId", external, "poId", order, "supplierId", supplier,
                "shipmentReference", "TRIP", "expectedDate", "2027-04-02", "pallets", List.of("PALLET"),
                "cartons", List.of(Map.of("code", "CARTON", "pallet", "PALLET")),
                "lines", List.of(Map.of("poLineId", line, "uom", "CS", "quantity", qty, "carton", "CARTON")));
    }

    JSONObject first(Fixture fixture, String collection) throws Exception {
        return json(call("GET", fixture.path + "/" + collection, null, null, null), 200).getJSONArray("items").getJSONObject(0);
    }

    Fixture fixture() throws Exception {
        long tenant = catalog("/api/v1/tenants", "IN_TEST_" + UUID.randomUUID().toString().substring(0, 8)
                .toUpperCase(Locale.ROOT));
        tenants.add(tenant);
        long company = catalog("/api/v1/tenants/" + tenant + "/companies", "CO");
        long warehouse = catalog("/api/v1/companies/" + company + "/warehouses", "WH");
        long zone = catalog("/api/v1/warehouses/" + warehouse + "/zones", "OPERATING");
        return new Fixture(path(tenant, warehouse), tenant, warehouse, zone);
    }

    long location(Fixture fixture, String code, String kind, String capacity) throws Exception {
        long location = catalog("/api/v1/warehouses/" + fixture.warehouse + "/zones/" + fixture.zone + "/locations", code);
        var input = new java.util.LinkedHashMap<String, Object>(Map.of("kind", kind, "status", "ACTIVE",
                "hazmatAllowed", false, "priority", 1));
        if (capacity != null) input.put("capacity", capacity);
        json(call("PUT", fixture.path + "/location-profiles/" + location, input, "\"0\"", null), 200);
        return location;
    }

    HttpResponse<String> policy(Fixture fixture, boolean inspection) throws Exception {
        var response = call("PUT", fixture.path + "/policy", policyInput(inspection), "\"0\"", null);
        json(response, 200);
        return response;
    }

    Map<String, ?> policyInput(boolean inspection) {
        return Map.ofEntries(Map.entry("overReceiptPercent", "0"), Map.entry("underReceipt", "EXCEPTION"),
                Map.entry("requireAsn", false), Map.entry("requireInspection", inspection), Map.entry("requireLot", false),
                Map.entry("requireSerial", false), Map.entry("minExpiryDays", 2), Map.entry("allowItemMix", false),
                Map.entry("allowLotMix", false), Map.entry("putawayOrder", "PRIORITY"), Map.entry("defaultPriority", 10));
    }

    long catalog(String path, String code) throws Exception {
        var record = json(call("POST", path, Map.of("code", code, "name", code), null, null), 201);
        long id = record.getLong("id");
        catalog.add(path + "/" + id);
        return id;
    }

    static String path(long tenant, long warehouse) {
        return "/api/v1/inbound/tenants/" + tenant + "/warehouses/" + warehouse;
    }

    HttpResponse<String> call(String method, String path, Map<String, ?> payload, String match, String key) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + token);
        if (match != null) request.header("If-Match", match);
        if (key != null) request.header("Idempotency-Key", key);
        if (payload != null) request.header("Content-Type", "application/json");
        return http.send(request.method(method, payload == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(new JSONObject(payload).toString())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static JSONObject json(HttpResponse<String> response, int status) throws Exception {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        return new JSONObject(response.body());
    }

    @AfterEach
    void cleanup() throws Exception {
        try {
            try (var owner = DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"),
                    System.getenv("WAREHOUSE_MIGRATION_USER"), System.getenv("WAREHOUSE_MIGRATION_PASSWORD"))) {
                assertThat(owner.getCatalog()).isEqualTo("warehouse_os_test");
                owner.setAutoCommit(false);
                for (long tenant : tenants) purge(owner, tenant);
                owner.commit();
            }
            for (String record : catalog.reversed()) {
                assertThat(call("DELETE", record, null, null, null).statusCode()).isIn(204, 404);
            }
        } finally {
            http.close();
        }
    }

    private void purge(Connection owner, long tenant) throws Exception {
        for (String table : new String[] {"event.operation_key", "event.outbox_event", "putaway.putaway_confirmation",
                "putaway.putaway_exception", "putaway.putaway_candidate", "putaway.putaway_assignment", "task.task_status_history",
                "task.work_task", "putaway.putaway_request", "putaway.putaway_rule", "putaway.putaway_strategy", "quality.inspection_result",
                "quality.inspection_request", "inbound.receipt_exception",
                "inbound.receipt_status_history", "inbound.receipt_confirmation", "inbound.receipt_line",
                "inbound.receipt_lpn", "inbound.receipt", "inbound.inbound_shipment",
                "inbound.dock_appointment", "inbound.asn_line", "inbound.asn_carton",
                "inbound.asn_pallet", "inbound.asn", "inbound.purchase_order_schedule", "inbound.purchase_order_line",
                "inbound.purchase_order", "inventory.inventory_transaction",
                "inventory.inventory_hold", "inventory.inventory_serial", "inventory.inventory_balance", "inventory.lpn_detail",
                "inventory.inventory_lot", "inventory.inventory_lpn", "config.receiving_policy", "config.location_profile",
                "config.operating_warehouse", "master.item_warehouse", "master.item_barcode", "master.item_uom", "master.item_dimension",
                "master.item_master", "master.supplier_master"}) {
            try (var delete = owner.prepareStatement("DELETE FROM " + table + " WHERE tenant_id = ?")) {
                delete.setLong(1, tenant);
                delete.executeUpdate();
            }
        }
    }
}
