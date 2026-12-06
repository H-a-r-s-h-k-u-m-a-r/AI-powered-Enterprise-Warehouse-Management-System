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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
    private static com.sun.net.httpserver.HttpServer recoveryReceiver;
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.require(registry);
        registry.add("WAREHOUSE_ENDPOINT_SUPPORT_FIXTURE", () -> "http://127.0.0.1:"+recoveryReceiver.getAddress().getPort()+"/fixture");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;
    @Autowired org.springframework.context.ApplicationContext context;

    @BeforeAll
    static void startRecoveryReceiver() throws Exception {
        recoveryReceiver=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        recoveryReceiver.createContext("/fixture",exchange->{
            try (exchange) {
                String id=exchange.getRequestHeaders().getFirst("X-WarehouseOS-Event-ID");
                if (id==null || !id.equals(exchange.getRequestHeaders().getFirst("Idempotency-Key"))) {
                    exchange.sendResponseHeaders(400,-1);
                    return;
                }
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("X-WarehouseOS-Acknowledgement",id);
                exchange.sendResponseHeaders(204,-1);
            }
        });
        recoveryReceiver.start();
    }

    @AfterAll
    static void stopRecoveryReceiver() { if (recoveryReceiver!=null) recoveryReceiver.stop(0); }

    private final HttpClient http = HttpClient.newHttpClient();
    private final ArrayList<String> catalog = new ArrayList<>();
    private final ArrayList<Long> tenants = new ArrayList<>();
    private final ArrayList<String> recoveryGrants = new ArrayList<>();
    private final ArrayList<Long> fixtureRoles = new ArrayList<>();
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
        var summary = json(call("GET", inventory(fixture) + "/summary?q=PRODUCT", null, null, null), 200)
                .getJSONArray("items").getJSONObject(0);
        assertThat(summary.getString("on_hand")).isEqualTo("2");
        assertThat(summary.getString("staged")).isEqualTo("2");
        assertThat(summary.getString("available")).isEqualTo("0");
        assertThat(jdbc.queryForObject("""
                SELECT sum(stock_delta) FROM inventory.inventory_transaction WHERE tenant_id = ? AND warehouse_id = ?
                """, java.math.BigDecimal.class, fixture.tenant, fixture.warehouse)).isEqualByComparingTo("2");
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
    void preservesAnOpenReceiptPolicyWhenAReceivingDraftActivates() throws Exception {
        var fixture = fixture();
        policy(fixture, false);
        long receiving = location(fixture, "RECEIVE", "RECEIVING", null);
        var product = product(fixture, false, false);
        long firstOrder = createOrder(fixture, product, "1");
        long originalLine = first(fixture, "purchase-order-lines").getLong("id");
        String originalReceipt = openReceipt(fixture, firstOrder, null, receiving, "PINNED");

        String drafts = policyDrafts(fixture, "RECEIVING");
        var draft = json(call("POST", drafts, policyInput(true), "\"1\"", null), 201);
        assertThat(draft.getString("status")).isEqualTo("DRAFT");
        String proposal = drafts + "/" + draft.getString("id");
        assertThat(call("GET", policyDrafts(fixture, "INVENTORY") + "/" + draft.getString("id"), null, null, null)
                .statusCode()).isEqualTo(404);
        assertThat(json(call("POST", proposal + "/validate", null, "\"0\"", null), 200)
                .getString("status")).isEqualTo("VALIDATED");
        assertThat(json(call("GET", fixture.path + "/policy", null, null, null), 200)
                .getBoolean("require_inspection")).isFalse();
        var active = json(call("POST", proposal + "/activate", null, "\"1\"", null), 200);
        assertThat(active.getString("status")).isEqualTo("ACTIVE");
        assertThat(active.getLong("installed_revision")).isEqualTo(2);

        var existing = json(call("POST", originalReceipt + "/scan", scan(originalLine, "1", "EA", false), null, "pinned"), 200);
        assertThat(existing.getString("disposition")).isEqualTo("AVAILABLE");
        long nextOrder = json(call("POST", fixture.path + "/purchase-orders", order(product, "PO-NEXT", "NEXT", "EA", "1"),
                null, null), 201).getLong("id");
        long nextLine = jdbc.queryForObject("SELECT id FROM inbound.purchase_order_line WHERE tenant_id=? AND purchase_order_id=?",
                Long.class, fixture.tenant, nextOrder);
        String newReceipt = openReceipt(fixture, nextOrder, null, receiving, "NEW-REVISION");
        var next = json(call("POST", newReceipt + "/scan", scan(nextLine, "1", "EA", false), null, "new-revision"), 200);
        assertThat(next.getString("disposition")).isEqualTo("QUARANTINE");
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
        long overdueAsn = json(call("POST", fixture.path + "/asns", overdue, null, null), 201).getLong("id");
        String receipt = openReceipt(fixture, po, null, receiving, "DIAG");
        long rowId = Long.parseLong(receipt.substring(receipt.lastIndexOf('/') + 1));
        jdbc.update("UPDATE inbound.receipt SET created_at = created_at - interval '3 minutes' WHERE id = ?", rowId);
        assertThat(diagnostics(fixture)).contains("MISSING_ASN_RECEIPT", "STUCK_RECEIVING");
        supportScenario(fixture, "INBOUND", "ASN", overdueAsn, "MISSING_ASN_RECEIPT");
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

    record Stored(Fixture fixture, Product product, long balance, long storage) {}

    record DemandFixture(Fixture fixture,Product product, String root) {}

    String wave(Fixture fixture) {
        return "/api/v1/waves/tenants/"+fixture.tenant()+"/warehouses/"+fixture.warehouse();
    }

    long openDemand(DemandFixture fixture,String code,String amount) throws Exception {
        String root=fixture.root()+"/orders";
        long id=json(call("POST",root,demand("code",code,"PRODUCT","EA",amount),null,code),200).getLong("id");
        json(call("POST",root+"/"+id+"/validate",null,"\"0\"",null),200);
        return id;
    }

    long strategy(String root,String code,String order,String pack) throws Exception {
        return json(call("PUT",root+"/strategies",Map.of("code",code,"ordering",order,"packaging",pack,"preferPickFace",false,
                "consolidate",false),"\"0\"",null),200).getLong("id");
    }

    long releasePolicy(String root,String code,boolean face,boolean cancel) throws Exception {
        return json(call("PUT",root+"/policies",Map.of("code",code,"allowPartial",false,"shortageAction","BLOCK",
                "requirePickFace",face,"reservationMinutes",120,"allowReleasedCancel",cancel),"\"0\"",null),200).getLong("id");
    }

    long manualWave(String root,String code,long strategy,long policy,Long... orders) throws Exception {
        return json(call("POST",root+"/waves",Map.of("code",code,"strategyId",strategy,"policyId",policy,
                "selection",Map.of("orderIds",List.of(orders))),null,code),200).getLong("id");
    }

    @Test
    void protectsActivePutawayAssignmentsAndPublishesVersionedStrategies() throws Exception {
        var fixture = fixture();
        policy(fixture, false);
        long station = location(fixture, "RECEIVING", "RECEIVING", null);
        location(fixture, "STORAGE", "STORAGE", "12");
        String strategies = fixture.path + "/putaway-strategies";
        var options = List.of(Map.of("zoneId", fixture.zone, "priority", 1));
        var installed = json(call("POST", strategies,
                Map.of("code","FIRST","ordering","PRIORITY","rules",options), null, null), 201);
        assertThat(installed.getLong("revision")).isEqualTo(1);
        long po = createOrder(fixture, product(fixture, false, false), "2");
        long line = first(fixture, "purchase-order-lines").getLong("id");
        String receipt = openReceipt(fixture, po, null, station, "PUTAWAY-POLICY");
        var received = scan(line, "2", "EA", false);
        received.put("lpnCode", "POLICY-PALLET");
        long balance = json(call("POST", receipt + "/scan", received, null, "strategy-stock"), 200).getLong("balance_id");
        long task = json(call("POST", fixture.path + "/putaway-requests", Map.of("balanceId", balance), null, null), 200)
                .getLong("task_id");
        String draft = stagePolicyDraft(policyDrafts(fixture, "PUTAWAY"), "",
                Map.of("code","SECOND","ordering","CONSOLIDATE","rules",options), 1);
        assertThat(call("POST", draft + "/activate", null, "\"1\"", null).statusCode()).isEqualTo(409);
        String taskApi = fixture.path + "/putaway-tasks/" + task;
        json(call("POST", taskApi + "/start", null, "\"0\"", null), 200);
        json(call("POST", taskApi + "/confirm", Map.of("lpn","POLICY-PALLET","destination","STORAGE"), "\"1\"", null), 200);
        assertThat(json(call("POST", draft + "/activate", null, "\"1\"", null), 200)
                .getLong("installed_revision")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT status FROM putaway.putaway_strategy WHERE id=?", String.class, installed.getLong("id")))
                .isEqualTo("INACTIVE");
        var next=first(fixture, "putaway-strategies");
        json(call("POST", strategies + "/" + next.getLong("id") + "/deactivate", null, "\"0\"", null), 200);
        assertThat(json(call("GET", draft, null, null, null), 200).getString("status")).isEqualTo("RETIRED");
        assertStock(fixture, "2");
    }

    @Test
    void stagesAutomationTimingWithoutChangingControllerIdentity() throws Exception {
        var fixture = fixture();
        var simulator = simulator(automation(fixture), "TIMING", "GENERIC", null, null, 60);
        String drafts = policyDrafts(fixture, "AUTOMATION");
        var input = Map.of("heartbeatSeconds", 90, "acknowledgementSeconds", 60, "queueSeconds", 180);
        assertThat(call("POST", policyDrafts(fixture(), "AUTOMATION") + "?code=" + simulator.controller(),
                input, "\"0\"", null).statusCode()).isEqualTo(404);
        String draft = stagePolicyDraft(drafts, "?code=" + simulator.controller(), input, 0);
        assertThat(call("POST", draft + "/activate", null, "\"1\"", null).statusCode()).isEqualTo(409);
        jdbc.update("UPDATE automation.connection_session SET last_heartbeat_at=clock_timestamp()-interval '3 minutes' WHERE controller_id=?",
                simulator.controller());
        assertThat(jdbc.queryForObject("SELECT connection_status FROM automation.controller_status WHERE id=?",
                String.class, simulator.controller())).isEqualTo("STALE");
        assertThat(call("POST", draft + "/activate", null, "\"1\"", null).statusCode()).isEqualTo(409);
        json(call("POST", simulator.url() + "/disconnect", Map.of("session", simulator.session()), null, null), 200);
        assertThat(json(call("POST", draft + "/activate", null, "\"1\"", null), 200)
                .getLong("installed_revision")).isEqualTo(1);
        var effective = jdbc.queryForMap("SELECT * FROM automation.controller_status WHERE id=?", simulator.controller());
        assertThat(effective).containsEntry("code", "TIMING").containsEntry("status","ENABLED")
                .containsEntry("service_account_id", null).containsEntry("heartbeat_seconds",90)
                .containsEntry("acknowledgement_seconds",60).containsEntry("queue_seconds",180);
    }

    String stagePolicyDraft(String base,String query,Map<String,?> input,long revision) throws Exception {
        var draft = json(call("POST", base + query, input, "\"" + revision + "\"", null), 201);
        String url = base + "/" + draft.getString("id");
        json(call("POST", url + "/validate", null, "\"0\"", null), 200);
        return url;
    }

    @Test
    void stagesWavePoliciesByCodeAndProtectsLivePlansUntilRelease() throws Exception {
        var stored = storeStock("3");
        var fixture = stored.fixture();
        String waves = wave(fixture);
        var buyer = buyer(fixture, stored.product());
        long strategy = strategy(waves, "KEYED", "FIFO", "EACH");
        long policy = releasePolicy(waves, "KEYED", false, true);
        long wave = manualWave(waves, "KEYED-WAVE", strategy, policy, openDemand(buyer, "KEYED-DEMAND", "1"));
        readyWave(waves, wave);
        String pickingDraft = stagePolicyDraft(policyDrafts(fixture,"PICKING"), "?code=" + stored.storage(),
                Map.of("pickFace",true,"strategyPriority",1), 0);
        assertThat(call("POST", pickingDraft + "/activate", null, "\"1\"", null).statusCode()).isEqualTo(409);

        String allocations = policyDrafts(fixture, "ALLOCATION");
        var rules = List.of(Map.of("zoneId", fixture.zone, "allowed", true, "priority", 2));
        var input = Map.<String, Object>of("code", "keyed", "ordering", "FEFO", "packaging", "EACH",
                "preferPickFace", false, "consolidate", false, "rules", rules);
        var other = fixture();
        var wrongZone = new java.util.HashMap<>(input);
        wrongZone.put("rules", List.of(Map.of("zoneId", other.zone, "allowed", true, "priority", 2)));
        assertThat(call("POST", allocations, wrongZone, "\"1\"", null).statusCode()).isEqualTo(400);
        var allocation = json(call("POST", allocations, input, "\"1\"", null), 201);
        assertThat(allocation.getString("policy_key")).isEqualTo("KEYED");
        String allocationDraft = allocations + "/" + allocation.getString("id");
        assertThat(json(call("GET", allocations + "?code=keyed", null, null, null), 200)
                .getLong("totalElements")).isEqualTo(1);
        assertThat(json(call("GET", allocations + "?code=OTHER", null, null, null), 200)
                .getLong("totalElements")).isZero();
        assertThat(call("GET", policyDrafts(other, "ALLOCATION") + "/" + allocation.getString("id"), null, null, null)
                .statusCode()).isEqualTo(404);
        json(call("POST", allocationDraft + "/validate", null, "\"0\"", null), 200);
        assertThat(call("POST", allocationDraft + "/activate", null, "\"1\"", null).statusCode()).isEqualTo(409);

        String releases = policyDrafts(fixture, "WAVE_RELEASE");
        var release = new java.util.HashMap<String, Object>(Map.of("code", "UNUSED", "allowPartial", true,
                "shortageAction", "LEAVE_OPEN", "requirePickFace", false, "reservationMinutes", 60,
                "allowReleasedCancel", false));
        var independent = json(call("POST", releases, release, "\"0\"", null), 201);
        String unrelatedDraft = releases + "/" + independent.getString("id");
        json(call("POST", unrelatedDraft + "/validate", null, "\"0\"", null), 200);
        assertThat(json(call("POST", unrelatedDraft + "/activate", null, "\"1\"", null), 200)
                .getLong("installed_revision")).isEqualTo(1);
        release.put("code", "KEYED");
        var pending = json(call("POST", releases, release, "\"1\"", null), 201);
        String releaseDraft = releases + "/" + pending.getString("id");
        json(call("POST", releaseDraft + "/validate", null, "\"0\"", null), 200);
        assertThat(call("POST", releaseDraft + "/activate", null, "\"1\"", null).statusCode()).isEqualTo(409);

        var held = json(call("POST", waves + "/waves/" + wave + "/hold",
                Map.of("notes", "Review keyed policy changes"), "\"2\"", null), 200);
        assertThat(held.getString("status")).isEqualTo("HELD");
        assertThat(call("POST", releaseDraft + "/activate", null, "\"1\"", null).statusCode()).isEqualTo(409);
        var resumed = json(call("POST", waves + "/waves/" + wave + "/resume",
                Map.of("notes", "Release under the installed policies"), "\"" + held.getLong("version") + "\"", null), 200);
        assertThat(resumed.getString("status")).isEqualTo("PLANNED");
        json(releaseWave(waves, wave, "keyed-policy-pinned", "\"" + resumed.getLong("version") + "\""), 200);
        assertThat(json(call("POST", allocationDraft + "/activate", null, "\"1\"", null), 200)
                .getLong("installed_revision")).isEqualTo(2);
        assertThat(json(call("POST", releaseDraft + "/activate", null, "\"1\"", null), 200)
                .getLong("installed_revision")).isEqualTo(2);
        assertThat(json(call("POST", pickingDraft + "/activate", null, "\"1\"", null), 200)
                .getLong("installed_revision")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT policy_id FROM wave.wave_header WHERE id=?", Long.class, wave)).isEqualTo(policy);
        assertThat(jdbc.queryForObject("SELECT strategy_id FROM wave.wave_header WHERE id=?", Long.class, wave)).isEqualTo(strategy);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory.reservation WHERE tenant_id=? AND status='ACTIVE'",
                Long.class, fixture.tenant)).isEqualTo(1);
        assertStock(fixture, "3");
    }

    @Test
    void plansSharedSupplyAndBuildsTemplateWavesWithoutReservations() throws Exception {
        var stored=storeStock("8");
        var buyer=buyer(stored.fixture(),stored.product());
        String root=wave(stored.fixture());
        long strategy=strategy(root,"FEFO","FEFO","EACH");
        long policy=releasePolicy(root,"STRICT",false,true);
        long first=openDemand(buyer,"FIRST","6"),second=openDemand(buyer,"SECOND","6");
        long wave=manualWave(root,"MANUAL",strategy,policy,first,second);
        var plan=json(call("POST",root+"/waves/"+wave+"/plan",null,"\"0\"",null),200);
        assertThat(plan.getString("status")).isEqualTo("PLAN_FAILED");
        assertThat(plan.getString("planned_quantity")).isEqualTo("8");
        assertThat(plan.getString("shortage_quantity")).isEqualTo("4");
        var candidates=json(call("GET",root+"/candidates?waveId="+wave,null,null,null),200);
        assertThat(candidates.getLong("totalElements")).isEqualTo(2);
        assertThat(candidates.toString()).contains("SELECTED");
        assertThat(json(call("GET",root+"/demand-summary?waveId="+wave,null,null,null),200).getJSONArray("items")
                .getJSONObject(0).getString("quantity")).isEqualTo("12");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory.reservation WHERE tenant_id=?",
                Long.class,buyer.fixture().tenant())).isZero();
        assertThat(jdbc.queryForObject("SELECT quantity FROM inventory.inventory_balance WHERE id=?",
                java.math.BigDecimal.class,stored.balance())).isEqualByComparingTo("8");
        long template=json(call("PUT",root+"/templates",Map.of("code","SINGLE","strategyId",strategy,"policyId",policy,
                "maxOrders",1,"maxLines",1,"maxUnits","6","orderType","CUSTOMER","priority","NORMAL","startDays",0,"endDays",7),
                "\"0\"",null),200).getLong("id");
        long auto=json(call("POST",root+"/waves",Map.of("code","AUTO","templateId",template,"autoSelect",true),null,"automatic"),
                200).getLong("id");
        var selected=json(call("GET",root+"/demand?waveId="+auto,null,null,null),200).getJSONArray("items");
        assertThat(selected.length()).isEqualTo(1);
        assertThat(selected.getJSONObject(0).getLong("order_id")).isEqualTo(first);
        assertThat(call("POST",root+"/waves/"+auto+"/demand",Map.of("orderIds",List.of(second)),"\"0\"",null).statusCode()).isEqualTo(409);
        assertThat(json(call("GET",root+"/eligible-orders?orderType=CUSTOMER&priority=NORMAL",null,null,null),200)
                .getLong("totalElements")).isEqualTo(2);
    }

    @Test
    void identifiesPickFaceShortagesAndRequiresRealStockBeforePlanningPicks() throws Exception {
        var stored=storeStock("8");
        var buyer=buyer(stored.fixture(),stored.product());
        String root=wave(stored.fixture());
        long strategy=strategy(root,"FIFO","FIFO","EACH"), policy=releasePolicy(root,"FACES",true,true);
        long order=openDemand(buyer,"FACE-ORDER","5"), wave=manualWave(root,"FACE-WAVE",strategy,policy,order);
        var shortPlan=json(call("POST",root+"/waves/"+wave+"/plan",null,"\"0\"",null),200);
        assertThat(shortPlan.getString("planned_quantity")).isEqualTo("0");
        assertThat(json(call("GET",root+"/shortages?waveId="+wave,null,null,null),200).toString()).contains("PICK_FACE_SHORTAGE");
        var replenishment=json(call("GET",root+"/replenishment?waveId="+wave,null,null,null),200)
                .getJSONArray("items").getJSONObject(0);
        assertThat(replenishment.getString("reserve_quantity")).isEqualTo("5");
        assertThat(json(call("GET",root+"/diagnostics?waveId="+wave,null,null,null),200).toString()).contains("REPLENISHMENT_REQUIRED");
        assertThat(json(call("GET",root+"/tasks?waveId="+wave,null,null,null),200).getLong("totalElements")).isZero();
        String incident=supportScenario(stored.fixture(), "WAVE", "WAVE", wave, "ALLOCATION_SHORTAGE");
        json(call("PUT",root+"/pick-locations/"+stored.storage(),Map.of("pickFace",true,"strategyPriority",2),"\"0\"",null),200);
        JSONObject ready;
        if (incident!=null) {
            String recovery=recoveryPlan(stored.fixture(),incident,"REPLAN_WAVE");
            long physical=jdbc.queryForObject("SELECT sum(quantity) FROM inventory.inventory_balance WHERE tenant_id=?",Long.class,stored.fixture().tenant());
            var receipt=json(call("POST",recovery+"/execute",Map.of("revision",1,"sequence",1,"confirmed",true),null,null),200);
            assertThat(receipt.getJSONObject("after").getString("status")).isEqualTo("PLANNED");
            assertThat(jdbc.queryForObject("SELECT sum(quantity) FROM inventory.inventory_balance WHERE tenant_id=?",Long.class,stored.fixture().tenant())).isEqualTo(physical);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory.reservation WHERE tenant_id=?",Long.class,stored.fixture().tenant())).isZero();
            ready=json(call("GET",root+"/waves/"+wave,null,null,null),200);
            assertThat(jdbc.queryForObject("SELECT plan_version FROM wave.wave_plan WHERE id=(SELECT active_plan_id FROM wave.wave_header WHERE id=?)",Long.class,wave)).isEqualTo(2);
        } else {
            ready=json(call("POST",root+"/waves/"+wave+"/plan",null,"\"2\"",null),200);
            assertThat(ready.getString("planned_quantity")).isEqualTo("5");
            assertThat(ready.getString("plan_version")).isEqualTo("2");
        }
        assertThat(ready.getString("status")).isEqualTo("PLANNED");
        verifySupport(incident);
    }

    HttpResponse<String> releaseWave(String root,long wave,String key,String version) throws Exception {
        return call("POST",root+"/waves/"+wave+"/release",Map.of("planVersion",1,"confirmed",true),version,key);
    }

    void readyWave(String root,long wave) throws Exception {
        assertThat(json(call("POST",root+"/waves/"+wave+"/plan",null,"\"0\"",null),200).getString("status")).isEqualTo("PLANNED");
    }

    @Test
    void serializesCompetingWaveReleasesAndCancelsOnlyUnstartedPicks() throws Exception {
        var stored=storeStock("8");
        var buyer=buyer(stored.fixture(),stored.product());
        String root=wave(stored.fixture());
        long strategy=strategy(root,"FIFO","FIFO","EACH"), policy=releasePolicy(root,"REVERSE",false,true);
        long orderOne=openDemand(buyer,"LEFT","5"),orderTwo=openDemand(buyer,"RIGHT","5");
        long left=manualWave(root,"LEFT-WAVE",strategy,policy,orderOne), right=manualWave(root,"RIGHT-WAVE",strategy,policy,orderTwo);
        readyWave(root,left);
        readyWave(root,right);
        assertThat(as(System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN"),"POST",root+"/waves/"+left+"/release",
                Map.of("planVersion",1,"confirmed",true),"\"2\"","forbidden").statusCode()).isEqualTo(403);
        HttpResponse<String> first;
        HttpResponse<String> second;
        try (var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var a=pool.submit(() -> releaseWave(root,left,"release-left","\"2\""));
            var b=pool.submit(() -> releaseWave(root,right,"release-right","\"2\""));
            first=a.get(); second=b.get();
        }
        assertThat(List.of(first.statusCode(),second.statusCode())).containsExactlyInAnyOrder(200,409);
        boolean firstReleased=first.statusCode()==200;
        long winner=firstReleased?left:right, loser=firstReleased?right:left, order=firstReleased?orderOne:orderTwo;
        String key=firstReleased?"release-left":"release-right";
        var result=json(firstReleased?first:second,200);
        assertThat(json(releaseWave(root,winner,key,"\"2\""),200).getString("release_id")).isEqualTo(result.getString("release_id"));
        assertThat(json(call("GET",root+"/waves/"+loser,null,null,null),200).getString("status")).isEqualTo("RELEASE_FAILED");
        assertThat(json(call("GET",root+"/diagnostics?waveId="+loser,null,null,null),200).toString()).contains("STALE_WAVE_PLAN");
        var tasks=json(call("GET",root+"/tasks?waveId="+winner,null,null,null),200).getJSONArray("items");
        assertThat(tasks.length()).isEqualTo(1);
        var task=tasks.getJSONObject(0);
        assertThat(task.getString("status")).isEqualTo("READY");
        assertThat(task.getString("picking_method")).isEqualTo("EACH");
        assertThat(task.getString("quantity")).isEqualTo("5");
        assertThat(call("POST",inventory(stored.fixture())+"/reservations/"+task.getString("reservation_id")+"/cancel",
                null,"\"0\"",null).statusCode()).isEqualTo(409);
        assertThat(json(call("GET",buyer.root()+"/lines?parent="+order,null,null,null),200).getJSONArray("items")
                .getJSONObject(0).getString("allocated_quantity")).isEqualTo("5");
        assertThat(jdbc.queryForObject("SELECT sum(remaining_quantity) FROM inventory.reservation WHERE tenant_id=? AND status='ACTIVE'",
                java.math.BigDecimal.class,stored.fixture().tenant())).isEqualByComparingTo("5");
        assertThat(jdbc.queryForObject("SELECT quantity FROM inventory.inventory_balance WHERE id=?",
                java.math.BigDecimal.class,stored.balance())).isEqualByComparingTo("8");
        try (var owner=DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"),System.getenv("WAREHOUSE_MIGRATION_USER"),
                System.getenv("WAREHOUSE_MIGRATION_PASSWORD"))) {
            assertThat(owner.getCatalog()).isEqualTo("warehouse_os_test");
            fault(owner,"UPDATE task.work_task SET status='IN_PROGRESS',version=1 WHERE tenant_id=? AND id=?",
                    stored.fixture().tenant(),task.getLong("task_id"));
            assertThat(call("POST",root+"/waves/"+winner+"/cancel",Map.of("notes","Cancel wave"),"\"4\"","advanced").statusCode()).isEqualTo(409);
            fault(owner,"UPDATE task.work_task SET status='READY',version=0 WHERE tenant_id=? AND id=?",
                    stored.fixture().tenant(),task.getLong("task_id"));
        }
        assertThat(json(call("POST",root+"/waves/"+winner+"/cancel",Map.of("notes","Cancel unstarted wave"),
                "\"4\"","reverse"),200).getString("status")).isEqualTo("CANCELLED");
        assertThat(json(call("GET",root+"/tasks?waveId="+winner,null,null,null),200).getJSONArray("items")
                .getJSONObject(0).getString("status")).isEqualTo("CANCELLED");
        assertThat(json(call("GET",buyer.root()+"/lines?parent="+order,null,null,null),200).getJSONArray("items")
                .getJSONObject(0).getString("allocated_quantity")).isEqualTo("0");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory.reservation WHERE tenant_id=? AND status='ACTIVE'",
                Long.class,stored.fixture().tenant())).isZero();
    }

    @Test
    void rollsBackReservationsCommitmentsAndTasksWhenReleasedEvidenceDisagrees() throws Exception {
        var stored=storeStock("8");
        var buyer=buyer(stored.fixture(),stored.product());
        String root=wave(stored.fixture());
        long strategy=strategy(root,"FEFO","FEFO","EACH"), policy=releasePolicy(root,"ROLLBACK",false,true);
        long order=openDemand(buyer,"ROLLBACK-DEMAND","5"), wave=manualWave(root,"ROLLBACK-WAVE",strategy,policy,order);
        readyWave(root,wave);
        try (var owner=DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"),System.getenv("WAREHOUSE_MIGRATION_USER"),
                System.getenv("WAREHOUSE_MIGRATION_PASSWORD"))) {
            assertThat(owner.getCatalog()).isEqualTo("warehouse_os_test");
            fault(owner,"UPDATE wave.allocation_candidate SET selected_quantity=selected_quantity-1 WHERE tenant_id=? AND wave_id=?",
                    stored.fixture().tenant(),wave);
        }
        assertThat(releaseWave(root,wave,"rollback","\"2\"").statusCode()).isEqualTo(409);
        for (String path : List.of("releases","allocations","tasks")) {
            assertThat(json(call("GET",root+"/"+path+"?waveId="+wave,null,null,null),200).getLong("totalElements")).isZero();
        }
        assertThat(json(call("GET",root+"/release-attempts?waveId="+wave,null,null,null),200).getJSONArray("items")
                .getJSONObject(0).getBoolean("success")).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory.reservation WHERE tenant_id=?",
                Long.class,stored.fixture().tenant())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbound.order_release_request WHERE tenant_id=?",
                Long.class,stored.fixture().tenant())).isZero();
        assertThat(jdbc.queryForList("SELECT event_type FROM event.outbox_event WHERE tenant_id=?",
                String.class,stored.fixture().tenant())).contains("wave.release.failed")
                .doesNotContain("wave.released","allocation.committed","pick.task.created");
    }

    @Test
    void serializesWaveReleaseAgainstSameDemandHoldCancellationMovementAndAdjustments() throws Exception {
        for (String competing : List.of("DEMAND","HOLD","CANCEL","MOVE","ADJUST")) {
            var stored=storeStock("8");
            var buyer=buyer(stored.fixture(),stored.product());
            String root=wave(stored.fixture()), inventory=inventory(stored.fixture());
            long config=strategy(root,"FIFO","FIFO","EACH"), policy=releasePolicy(root,"RACE",false,true);
            long order=openDemand(buyer,"RACE-ORDER","5"), wave=manualWave(root,"FIRST",config,policy,order);
            readyWave(root,wave);
            java.util.concurrent.Callable<HttpResponse<String>> action;
            switch (competing) {
                case "DEMAND" -> {
                    long other=manualWave(root,"SECOND",config,policy,order);
                    readyWave(root,other);
                    action=() -> releaseWave(root,other,"second","\"2\"");
                }
                case "HOLD" -> action=() -> call("POST",root+"/waves/"+wave+"/hold",Map.of("notes","Customer review"),"\"2\"",null);
                case "CANCEL" -> action=() -> call("POST",root+"/waves/"+wave+"/cancel",Map.of("notes","Cancel wave"),"\"2\"","race-cancel");
                case "MOVE" -> {
                    long destination=location(stored.fixture(),"TARGET","STORAGE","500");
                    action=() -> call("POST",inventory+"/movements",Map.of("balanceId",stored.balance(),"destinationLocationId",destination),
                            null,"race-move");
                }
                case "ADJUST" -> {
                    long reason=reason(stored.fixture(),"ADJUSTMENT","WAVE-GUARD");
                    inventoryPolicy(inventory,"10");
                    long adjustment=json(call("POST",inventory+"/adjustments",adjustment(reason,stored.balance(),"-4"),
                            null,"race-adjust"),200).getLong("id");
                    action=() -> call("POST",inventory+"/adjustments/"+adjustment+"/execute",null,"\"0\"","race-execute");
                }
                default -> throw new IllegalStateException();
            }
            try (var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                var first=pool.submit(() -> releaseWave(root,wave,"race-release","\"2\""));
                var second=pool.submit(action);
                var codes=List.of(first.get().statusCode(),second.get().statusCode());
                assertThat(codes.stream().filter(code -> code==200).count()).as(competing+" winner").isEqualTo(1);
                assertThat(codes).as(competing+" results").allMatch(code -> code==200 || code==409 || code==412);
            }
            assertThat(jdbc.queryForObject("SELECT COALESCE(sum(remaining_quantity),0) FROM inventory.reservation WHERE tenant_id=? AND status='ACTIVE'",
                    java.math.BigDecimal.class,stored.fixture().tenant())).isLessThanOrEqualTo(new java.math.BigDecimal("5"));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM wave.pick_detail WHERE tenant_id=?",
                    Long.class,stored.fixture().tenant())).isLessThanOrEqualTo(1);
        }
    }

    @Test
    void releasesPartialDemandWithManagedBackorderAndReversesItSafely() throws Exception {
        var stored=storeStock("4");
        var buyer=buyer(stored.fixture(),stored.product());
        String root=wave(stored.fixture());
        json(call("PUT",buyer.root()+"/policy",Map.ofEntries(Map.entry("timeZone","UTC"),Map.entry("planningDays",7),
                Map.entry("requireRoute",false),Map.entry("maxPriorityRank",4),Map.entry("lateShipAction","WARN"),
                Map.entry("allowPartial",true),Map.entry("shortageAction","BACKORDER"),Map.entry("allowSplit",true),
                Map.entry("allowBackorder",true),Map.entry("ageWarningDays",7)),"\"0\"",null),200);
        long reason=reason(stored.fixture(),"OTHER","DEFER-SHORTAGE");
        long policy=json(call("PUT",root+"/policies",Map.of("code","PARTIAL","allowPartial",true,"shortageAction","BACKORDER",
                "requirePickFace",false,"reservationMinutes",120,"allowReleasedCancel",true,"backorderReasonId",reason),
                "\"0\"",null),200).getLong("id");
        long config=strategy(root,"FIFO","FIFO","EACH"), order=openDemand(buyer,"PARTIAL-DEMAND","7");
        long id=manualWave(root,"PARTIAL-WAVE",config,policy,order);
        var plan=json(call("POST",root+"/waves/"+id+"/plan",null,"\"0\"",null),200);
        assertThat(plan.getString("planned_quantity")).isEqualTo("4");
        assertThat(plan.getString("shortage_quantity")).isEqualTo("3");
        json(call("POST",root+"/waves/"+id+"/hold",Map.of("notes","Review shortage"),"\"2\"",null),200);
        assertThat(releaseWave(root,id,"held","\"3\"").statusCode()).isEqualTo(409);
        json(call("POST",root+"/waves/"+id+"/resume",Map.of("notes","Allow partial release"),"\"3\"",null),200);
        assertThat(json(releaseWave(root,id,"partial-release","\"4\""),200).getString("status")).isEqualTo("RELEASED");
        var backorder=json(call("GET",buyer.root()+"/backorders?parent="+order,null,null,null),200).getJSONArray("items").getJSONObject(0);
        assertThat(backorder.getString("status")).isEqualTo("OPEN");
        assertThat(backorder.getString("quantity")).isEqualTo("3");
        json(call("POST",root+"/waves/"+id+"/cancel",Map.of("notes","Reverse unstarted release"),"\"6\"","cancel-partial"),200);
        assertThat(json(call("GET",buyer.root()+"/backorders/"+backorder.getString("id"),null,null,null),200)
                .getString("status")).isEqualTo("CANCELLED");
    }

    @Test
    void usesFifoFefoLotShelfLifeAndPackagingRulesForRealStock() throws Exception {
        var fixture=fixture();
        var policy=new java.util.LinkedHashMap<String,Object>(policyInput(false));
        policy.put("allowLotMix",true);
        json(call("PUT",fixture.path()+"/policy",policy,"\"0\"",null),200);
        long receiving=location(fixture,"RECEIVE","RECEIVING",null);
        location(fixture,"STORAGE","STORAGE","500");
        var product=product(fixture,true,false);
        var buyer=buyer(fixture,product);
        String master="/api/v1/master/tenants/"+fixture.tenant()+"/items/"+product.item();
        long palletUom=master(master+"/uoms",Map.of("code","PL","name","Pallet","baseFactor","24"));
        long caseUom=json(call("GET",master+"/uoms?q=CS",null,null,null),200).getJSONArray("items").getJSONObject(0).getLong("id");
        master(master+"/packaging",Map.of("kind","CASE","uomId",caseUom));
        master(master+"/packaging",Map.of("kind","PALLET","uomId",palletUom));
        try (var owner=DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"),System.getenv("WAREHOUSE_MIGRATION_USER"),
                System.getenv("WAREHOUSE_MIGRATION_PASSWORD"))) {
            assertThat(owner.getCatalog()).isEqualTo("warehouse_os_test");
            fault(owner,"UPDATE master.item_warehouse SET pick_mode='MIXED' WHERE tenant_id=? AND item_id=?",fixture.tenant(),product.item());
        }
        long po=createOrder(fixture,product,"36");
        String receipt=openReceipt(fixture,po,null,receiving,"WAVE-LOT");
        long lineId=first(fixture,"purchase-order-lines").getLong("id");
        var today=java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        for (String lot : List.of("FAR","NEAR")) {
            boolean far="FAR".equals(lot);
            var scan=scan(lineId,far?"24":"12","EA",false);
            scan.put("lot",lot);
            scan.put("lpnCode","LPN-"+lot);
            scan.put("lpnKind",far?"PALLET":"CARTON");
            scan.put("expiry",today.plusDays(far?30:5).toString());
            long balance=json(call("POST",receipt+"/scan",scan,null,lot),200).getLong("balance_id");
            long task=json(call("POST",fixture.path()+"/putaway-requests",Map.of("balanceId",balance),null,null),200).getLong("task_id");
            String putaway=fixture.path()+"/putaway-tasks/"+task;
            json(call("POST",putaway+"/start",null,"\"0\"",null),200);
            json(call("POST",putaway+"/confirm",Map.of("lpn","LPN-"+lot,"destination","STORAGE"),"\"1\"",null),200);
        }
        String root=wave(fixture);
        long strict=releasePolicy(root,"LOTS",false,true);
        record RuleCheck(String code,String ranking,String packaging,String amount,String lot,String method) {}
        var executionWaves = new java.util.LinkedHashMap<RuleCheck, Long>();
        for (var check : List.of(new RuleCheck("FIFO","FIFO","EACH","1","FAR","EACH"),
                new RuleCheck("FEFO","FEFO","EACH","1","NEAR","EACH"),
                new RuleCheck("CASE","FEFO","CASE","12","NEAR","CASE"),
                new RuleCheck("PALLET","FEFO","PALLET","24","FAR","PALLET"))) {
            long config=strategy(root,check.code(),check.ranking(),check.packaging());
            long order=openDemand(buyer,check.code(),check.amount());
            long wave=manualWave(root,check.code()+"-WAVE",config,strict,order);
            readyWave(root,wave);
            var selected=json(call("GET",root+"/candidates?waveId="+wave+"&status=SELECTED",null,null,null),200)
                    .getJSONArray("items").getJSONObject(0);
            assertThat(selected.getString("lot_code")).isEqualTo(check.lot());
            assertThat(selected.getString("picking_method")).isEqualTo(check.method());
            if (!"EACH".equals(check.method())) executionWaves.put(check, wave);
        }
        var line=Map.of("lineReference","1","item","PRODUCT","uom","EA","quantity","4","lot","NEAR","minShelfLifeDays",10);
        long order=json(call("POST",buyer.root()+"/orders",Map.of("code","SHELF","header",header("NORMAL"),"lines",List.of(line)),
                null,"shelf"),200).getLong("id");
        json(call("POST",buyer.root()+"/orders/"+order+"/validate",null,"\"0\"",null),200);
        long strictLot=manualWave(root,"SHELF-WAVE",strategy(root,"SHELF","FEFO","EACH"),strict,order);
        assertThat(json(call("POST",root+"/waves/"+strictLot+"/plan",null,"\"0\"",null),200).getString("planned_quantity")).isEqualTo("0");
        assertThat(json(call("GET",root+"/candidates?waveId="+strictLot,null,null,null),200).toString()).contains("SHELF_LIFE","LOT_MISMATCH");
        String execution = execution(fixture);
        long buffer = executionBuffer(fixture, "LOT-BUFFER", "36");
        for (var entry : executionWaves.entrySet()) {
            var check = entry.getKey();
            long wave = entry.getValue();
            json(releaseWave(root,wave,"release-"+check.code(),"\"2\""),200);
            var pending = json(call("GET", execution + "/tasks?parent=" + wave, null, null, null), 200).getJSONArray("items").getJSONObject(0);
            var group = new java.util.HashMap<String,Object>(Map.of("code", check.code() + "-GROUP", "waveId", wave,
                    "kind", "CASE".equals(check.method()) ? "ZONE" : "BATCH", "taskIds", List.of(pending.getLong("id"))));
            if ("CASE".equals(check.method())) group.put("zoneId", fixture.zone());
            long groupId = json(call("POST", execution + "/groups", group, null, null), 200).getLong("id");
            var task = startPick(execution, wave, buffer, "TOTE-" + check.code());
            var scan = new java.util.HashMap<String,Object>(Map.of("sourceLocation", "STORAGE", "sourceLpn", "LPN-" + check.lot(),
                    "lot", "WRONG", "item", "PRODUCT", "tote", "TOTE-" + check.code(), "quantity", check.amount(), "groupId", groupId));
            assertThat(call("POST", task + "/pick", scan, "\"2\"", "wrong-lot-"+check.code()).statusCode()).isEqualTo(400);
            scan.put("lot", check.lot());
            scan.put("quantity", "1");
            assertThat(call("POST", task + "/pick", scan, "\"2\"", "invalid-pack-"+check.code()).statusCode()).isEqualTo(400);
            scan.put("quantity", check.amount());
            assertThat(json(call("POST", task + "/pick", scan, "\"2\"", "confirm-"+check.code()), 200).getString("task_status"))
                    .isEqualTo("COMPLETED");
        }
        assertThat(jdbc.queryForObject("SELECT sum(quantity) FROM inventory.inventory_balance WHERE tenant_id=?",
                java.math.BigDecimal.class, fixture.tenant())).isEqualByComparingTo("36");
    }

    @Test
    void movesOnlyScannedSerialsDuringCommittedPicking() throws Exception {
        var fixture = fixture();
        policy(fixture, false);
        long receiving = location(fixture, "RECEIVE", "RECEIVING", null);
        location(fixture, "STORAGE", "STORAGE", "50");
        var product = product(fixture, false, true);
        var buyer = buyer(fixture, product);
        long po = createOrder(fixture, product, "2");
        String receipt = openReceipt(fixture, po, null, receiving, "SERIAL-PICK");
        var receive = scan(first(fixture, "purchase-order-lines").getLong("id"), "2", "EA", false);
        receive.put("lpnCode", "SERIAL-LPN");
        receive.put("serials", List.of("SERIAL-A", "SERIAL-B"));
        long balance = json(call("POST", receipt + "/scan", receive, null, "receive-serials"), 200).getLong("balance_id");
        long putaway = json(call("POST", fixture.path() + "/putaway-requests", Map.of("balanceId", balance), null, null), 200).getLong("task_id");
        String put = fixture.path() + "/putaway-tasks/" + putaway;
        json(call("POST", put + "/start", null, "\"0\"", null), 200);
        json(call("POST", put + "/confirm", Map.of("lpn", "SERIAL-LPN", "destination", "STORAGE"), "\"1\"", null), 200);
        String waves = wave(fixture), execution = execution(fixture);
        long order = openDemand(buyer, "SERIAL-PICK", "1");
        long wave = manualWave(waves, "SERIAL-WAVE", strategy(waves, "SERIAL", "FIFO", "EACH"),
                releasePolicy(waves, "SERIAL", false, true), order);
        readyWave(waves, wave);
        json(releaseWave(waves, wave, "release-serial", "\"2\""), 200);
        String task = startPick(execution, wave, executionBuffer(fixture, "SERIAL-BUFFER", "5"), "SERIAL-TOTE");
        var scan = new java.util.HashMap<String,Object>(Map.of("sourceLocation", "STORAGE", "sourceLpn", "SERIAL-LPN", "item", "PRODUCT",
                "tote", "SERIAL-TOTE", "quantity", "1", "serials", List.of("UNKNOWN")));
        assertThat(call("POST", task + "/pick", scan, "\"2\"", "unknown-serial").statusCode()).isEqualTo(400);
        scan.put("serials", List.of("SERIAL-B"));
        json(call("POST", task + "/pick", scan, "\"2\"", "known-serial"), 200);
        assertThat(jdbc.queryForList("""
                SELECT s.code||':'||l.code FROM inventory.inventory_serial s JOIN inventory.lpn_detail d ON d.id=s.detail_id
                JOIN inventory.inventory_lpn l ON l.id=d.lpn_id WHERE s.tenant_id=? AND s.status='STOCK' ORDER BY s.code
                """, String.class, fixture.tenant())).containsExactly("SERIAL-A:SERIAL-LPN", "SERIAL-B:SERIAL-TOTE");
    }

    private static String execution(Fixture fixture) {
        return "/api/v1/execution/tenants/" + fixture.tenant() + "/warehouses/" + fixture.warehouse();
    }

    private long executionBuffer(Fixture fixture, String code, String capacity) throws Exception {
        long buffer = catalog("/api/v1/warehouses/" + fixture.warehouse() + "/zones/" + fixture.zone() + "/locations", code);
        json(call("PUT", execution(fixture) + "/locations/" + buffer, Map.of("kind", "PICK_BUFFER", "capacity", capacity,
                "hazmatAllowed", false, "active", true), "\"0\"", null), 200);
        return buffer;
    }

    private String startPick(String execution, long wave, long buffer, String tote) throws Exception {
        var task = json(call("GET", execution + "/tasks?parent=" + wave, null, null, null), 200).getJSONArray("items").getJSONObject(0);
        json(call("POST", execution + "/pick-containers", Map.of("code", tote, "orderId", task.getLong("order_id"), "locationId", buffer),
                null, tote), 200);
        String endpoint = execution + "/tasks/" + task.getLong("id");
        json(call("POST", endpoint + "/claim", null, "\"0\"", null), 200);
        json(call("POST", endpoint + "/start", null, "\"1\"", null), 200);
        return endpoint;
    }

    @Test
    void excludesHeldReservedAndQuarantinedSupplyAndReturnsScopedDiagnostics() throws Exception {
        var stored=storeStock("8");
        var buyer=buyer(stored.fixture(),stored.product());
        String root=wave(stored.fixture()), inventory=inventory(stored.fixture());
        long demand=json(call("POST",inventory+"/demands",Map.of("itemId",stored.product().item(),"source","EXTERNAL","reference","ERP-1",
                "quantity","3"),null,null),200).getLong("id");
        json(call("POST",inventory+"/reservations",Map.of("demandId",demand,"balanceId",stored.balance(),"quantity","3","allowPartial",false,
                "expiresAt",java.time.OffsetDateTime.now().plusHours(4).toString()),null,"existing"),200);
        long hold=reason(stored.fixture(),"HOLD","GOOD-REVIEW");
        json(call("POST",inventory+"/holds",Map.of("balanceId",stored.balance(),"reasonCodeId",hold,"justification","Check five units",
                "quantity","5"),null,"quality-hold"),200);
        json(call("PUT",stored.fixture().path()+"/policy",policyInput(true),"\"1\"",null),200);
        long receiving=location(stored.fixture(),"QUALITY-IN","RECEIVING",null);
        long po=json(call("POST",stored.fixture().path()+"/purchase-orders",order(stored.product(),"QUALITY","QA-EXT","EA","2"),
                null,null),201).getLong("id");
        long line=jdbc.queryForObject("SELECT id FROM inbound.purchase_order_line WHERE purchase_order_id=?",Long.class,po);
        String receipt=openReceipt(stored.fixture(),po,null,receiving,"QUARANTINE");
        var input=scan(line,"2","EA",false);
        input.put("lpnCode","QA-LPN");
        json(call("POST",receipt+"/scan",input,null,"quarantine"),200);
        long config=strategy(root,"DIAG","FEFO","EACH"), release=releasePolicy(root,"DIAG",false,true);
        long order=openDemand(buyer,"DIAG-ORDER","1"), wave=manualWave(root,"DIAG-WAVE",config,release,order);
        assertThat(json(call("POST",root+"/waves/"+wave+"/plan",null,"\"0\"",null),200).getString("status")).isEqualTo("PLAN_FAILED");
        assertThat(json(call("GET",root+"/candidates?waveId="+wave,null,null,null),200).toString()).contains("INVENTORY_HELD","QUARANTINED");
        assertThat(json(call("GET",root+"/diagnostics?waveId="+wave,null,null,null),200).toString()).contains("WAVE_PLANNING_FAILURE",
                "ALLOCATION_SHORTAGE","INVENTORY_UNAVAILABLE","INVALID_INVENTORY_CANDIDATE");
        var another=fixture();
        assertThat(call("GET",wave(another)+"/waves/"+wave,null,null,null).statusCode()).isEqualTo(404);
        assertThat(as(System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN"),"GET",root+"/diagnostics",null,null,null).statusCode()).isEqualTo(403);
    }

    @Test
    void diagnosesMissingWaveReleaseEvidenceAndExpiredPickReservations() throws Exception {
        var stored=storeStock("8");
        var buyer=buyer(stored.fixture(),stored.product());
        String root=wave(stored.fixture());
        long strategy=strategy(root,"DIAG","FIFO","EACH"), policy=releasePolicy(root,"DIAG",false,true);
        long order=openDemand(buyer,"EVIDENCE","5"), wave=manualWave(root,"EVIDENCE",strategy,policy,order);
        readyWave(root,wave);
        json(releaseWave(root,wave,"evidence","\"2\""),200);
        long tenant=stored.fixture().tenant();
        var task=json(call("GET",root+"/tasks?waveId="+wave,null,null,null),200).getJSONArray("items").getJSONObject(0);
        try (var owner=DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"),System.getenv("WAREHOUSE_MIGRATION_USER"),
                System.getenv("WAREHOUSE_MIGRATION_PASSWORD"))) {
            assertThat(owner.getCatalog()).isEqualTo("warehouse_os_test");
            fault(owner,"UPDATE inventory.reservation SET expires_at=created_at + interval '1 microsecond' WHERE tenant_id=? AND id=?",
                    tenant,task.getLong("reservation_id"));
            assertThat(json(call("GET",root+"/tasks?waveId="+wave,null,null,null),200).getJSONArray("items")
                    .getJSONObject(0).getString("effective_status")).isEqualTo("RESERVATION_UNAVAILABLE");
            fault(owner,"DELETE FROM wave.pick_detail WHERE tenant_id=? AND id=?",tenant,task.getLong("id"));
            fault(owner,"DELETE FROM event.outbox_event WHERE tenant_id=? AND aggregate_id=? AND event_type='wave.released'",tenant,wave);
            fault(owner,"UPDATE outbound.order_fulfillment SET allocated_quantity=0 WHERE tenant_id=? AND order_id=?",tenant,order);
        }
        assertThat(json(call("GET",root+"/diagnostics?waveId="+wave,null,null,null),200).toString()).contains(
                "MISSING_RESERVATION","MISSING_PICK_TASK","MISSING_RELEASE_EVENT","INCONSISTENT_FULFILLMENT");
    }

    @Test
    void claimsWaveTasksExclusivelyAndRecordsScopedExecutionHistory() throws Exception {
        var stored = storeStock("8");
        var buyer = buyer(stored.fixture(), stored.product());
        String waves = wave(stored.fixture());
        String execution = "/api/v1/execution/tenants/" + stored.fixture().tenant() + "/warehouses/" + stored.fixture().warehouse();
        long strategy = strategy(waves, "QUEUE", "FIFO", "EACH");
        long policy = releasePolicy(waves, "QUEUE", false, true);
        long order = openDemand(buyer, "QUEUE-DEMAND", "5");
        long wave = manualWave(waves, "QUEUE", strategy, policy, order);
        readyWave(waves, wave);
        json(releaseWave(waves, wave, "release-queue", "\"2\""), 200);
        var queue = json(call("GET", execution + "/tasks?parent=" + wave + "&status=READY&q=QUEUE", null, null, null), 200);
        assertThat(queue.getLong("totalElements")).isEqualTo(1);
        long id = queue.getJSONArray("items").getJSONObject(0).getLong("id");
        String task = execution + "/tasks/" + id;
        var group = json(call("POST", execution + "/groups", Map.of("code", "WALK-01", "waveId", wave,
                "kind", "LIST", "taskIds", List.of(id)), null, null), 200);
        assertThat(json(call("GET", execution + "/group-members?parent=" + group.getLong("id"), null, null, null), 200)
                .getLong("totalElements")).isEqualTo(1);
        assertThat(as(System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN"), "POST", task + "/claim", null, "\"0\"", null)
                .statusCode()).isEqualTo(403);
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> call("POST", task + "/claim", null, "\"0\"", null));
            var b = pool.submit(() -> call("POST", task + "/claim", null, "\"0\"", null));
            assertThat(List.of(a.get().statusCode(), b.get().statusCode())).containsExactlyInAnyOrder(200, 412);
        }
        assertThat(json(call("POST", task + "/start", null, "\"1\"", null), 200).getString("status")).isEqualTo("IN_PROGRESS");
        assertThat(json(call("POST", task + "/hold", null, "\"2\"", null), 200).getString("status")).isEqualTo("HELD");
        assertThat(json(call("POST", task + "/resume", null, "\"3\"", null), 200).getString("status")).isEqualTo("IN_PROGRESS");
        json(call("POST", task + "/exception", Map.of("code", "REVIEW", "description", "Check source bin"),
                "\"4\"", null), 200);
        assertThat(json(call("GET", task, null, null, null), 200).getString("status")).isEqualTo("EXCEPTION");
        assertThat(json(call("GET", execution + "/history?parent=" + id, null, null, null), 200).toString())
                .contains("ASSIGN", "START", "HOLD", "RESUME", "EXCEPTION", "correlation_id");
        assertThat(jdbc.queryForList("SELECT event_type FROM event.outbox_event WHERE tenant_id=? AND aggregate_type='work_task' AND aggregate_id=?",
                String.class, stored.fixture().tenant(), id)).containsExactlyInAnyOrder("task.assigned", "task.started");
    }

    @Test
    void replenishesAnExistingReservationBeforeEnablingItsDependentPick() throws Exception {
        var stored = storeStock("8");
        var fixture = stored.fixture();
        var buyer = buyer(fixture, stored.product());
        String waves = wave(fixture);
        String execution = "/api/v1/execution/tenants/" + fixture.tenant() + "/warehouses/" + fixture.warehouse();
        long tooSmall = location(fixture, "SMALL-FACE", "STORAGE", "4");
        long face = location(fixture, "PICK-FACE", "STORAGE", "6");
        for (long location : new long[] {tooSmall, face}) {
            json(call("PUT", waves + "/pick-locations/" + location, Map.of("pickFace", true, "strategyPriority", 1), "\"0\"", null), 200);
        }
        long strategy = strategy(waves, "REFILL", "FIFO", "EACH");
        long policy = releasePolicy(waves, "REFILL", false, true);
        long wave = manualWave(waves, "REFILL", strategy, policy, openDemand(buyer, "REFILL-DEMAND", "5"));
        readyWave(waves, wave);
        json(releaseWave(waves, wave, "release-refill", "\"2\""), 200);
        var pick = json(call("GET", execution + "/tasks?parent=" + wave, null, null, null), 200).getJSONArray("items").getJSONObject(0);
        long task = pick.getLong("id"), reservation = pick.getLong("reservation_id");
        String replenish = execution + "/replenishment";
        assertThat(call("POST", replenish, Map.of("pickTaskId", task, "destinationLocationId", tooSmall), "\"0\"", "small")
                .statusCode()).isEqualTo(409);
        var request = json(call("POST", replenish, Map.of("pickTaskId", task, "destinationLocationId", face), "\"0\"", "move-to-face"), 200);
        assertThat(call("POST", execution + "/tasks/" + task + "/claim", null, "\"1\"", null).statusCode()).isEqualTo(409);
        String incident=supportScenario(fixture, "REPLENISHMENT", "WAVE", wave, "PICK_BLOCKED_BY_REPLENISHMENT");
        String prerequisite = execution + "/tasks/" + request.getLong("task_id");
        json(call("POST", prerequisite + "/claim", null, "\"0\"", null), 200);
        json(call("POST", prerequisite + "/start", null, "\"1\"", null), 200);
        String confirm = replenish + "/" + request.getLong("id") + "/confirm";
        assertThat(call("POST", confirm, Map.of("sourceLocation", "WRONG", "sourceLpn", "INVENTORY-1",
                "destination", "PICK-FACE", "destinationLpn", "FACE-1"), "\"0\"", "wrong").statusCode()).isEqualTo(400);
        var scans = Map.of("sourceLocation", "STORAGE", "sourceLpn", "INVENTORY-1", "destination", "PICK-FACE", "destinationLpn", "FACE-1");
        var result = json(call("POST", confirm, scans, "\"0\"", "rf-confirm"), 200);
        assertThat(result.getString("status")).isEqualTo("COMPLETED");
        assertThat(json(call("POST", confirm, scans, "\"0\"", "rf-confirm"), 200).getLong("id")).isEqualTo(result.getLong("id"));
        var ready = json(call("GET", execution + "/tasks/" + task, null, null, null), 200);
        assertThat(ready.getString("status")).isEqualTo("READY");
        assertThat(ready.getString("source_lpn")).isEqualTo("FACE-1");
        assertThat(ready.getLong("reservation_id")).isEqualTo(reservation);
        verifySupport(incident);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory.reservation WHERE tenant_id=?", Long.class, fixture.tenant())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT sum(quantity) FROM inventory.inventory_balance WHERE tenant_id=?",
                java.math.BigDecimal.class, fixture.tenant())).isEqualByComparingTo("8");
    }

    @Test
    void picksCommittedStockInPartialIdempotentScansWithoutReducingOnHand() throws Exception {
        var stored = storeStock("8");
        var fixture = stored.fixture();
        var buyer = buyer(fixture, stored.product());
        String waves = wave(fixture);
        String execution = "/api/v1/execution/tenants/" + fixture.tenant() + "/warehouses/" + fixture.warehouse();
        long buffer = catalog("/api/v1/warehouses/" + fixture.warehouse() + "/zones/" + fixture.zone() + "/locations", "BUFFER");
        json(call("PUT", execution + "/locations/" + buffer, Map.of("kind", "PICK_BUFFER", "capacity", "10",
                "hazmatAllowed", false, "active", true), "\"0\"", null), 200);
        master("/api/v1/master/tenants/" + fixture.tenant() + "/items/" + stored.product().item() + "/barcodes",
                Map.of("kind", "OTHER", "value", "SKU-BARCODE"));
        long strategy = strategy(waves, "PICK", "FIFO", "EACH"), policy = releasePolicy(waves, "PICK", false, true);
        long order = openDemand(buyer, "PICK-DEMAND", "5"), wave = manualWave(waves, "PICK", strategy, policy, order);
        readyWave(waves, wave);
        json(releaseWave(waves, wave, "release-pick", "\"2\""), 200);
        if (System.getenv("WAREHOUSE_COPILOT_ENGINE_PORT") != null || System.getenv("WAREHOUSE_TEST_PREDICTION_FALLBACK")!=null) {
            verifyPredictiveWork(fixture,stored.product().item(),wave);
        }
        json(call("POST", execution + "/pick-containers", Map.of("code", "TOTE-1", "orderId", order, "locationId", buffer),
                null, "tote"), 200);
        var ready = json(call("GET", execution + "/tasks?parent=" + wave, null, null, null), 200).getJSONArray("items").getJSONObject(0);
        String task = execution + "/tasks/" + ready.getLong("id");
        json(call("POST", task + "/claim", null, "\"0\"", null), 200);
        json(call("POST", task + "/start", null, "\"1\"", null), 200);
        var scan = new java.util.LinkedHashMap<String, Object>(Map.of("sourceLocation", "STORAGE", "sourceLpn", "INVENTORY-1",
                "tote", "TOTE-1", "item", "BAD", "quantity", "2"));
        assertThat(call("POST", task + "/pick", scan, "\"2\"", "bad-item").statusCode()).isEqualTo(400);
        scan.put("item", "SKU-BARCODE");
        scan.put("sourceLocation", "WRONG");
        assertThat(call("POST", task + "/pick", scan, "\"2\"", "bad-location").statusCode()).isEqualTo(400);
        scan.put("sourceLocation", "STORAGE");
        var first = json(call("POST", task + "/pick", scan, "\"2\"", "first"), 200);
        assertThat(first.getString("picked_quantity")).isEqualTo("2");
        assertThat(first.getString("task_status")).isEqualTo("IN_PROGRESS");
        assertThat(json(call("POST", task + "/pick", scan, "\"2\"", "first"), 200).getLong("id")).isEqualTo(first.getLong("id"));
        scan.put("quantity", "4");
        assertThat(call("POST", task + "/pick", scan, "\"3\"", "too-many").statusCode()).isEqualTo(409);
        scan.put("quantity", "3");
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var picked = pool.submit(() -> call("POST", task + "/pick", scan, "\"3\"", "second"));
            var cancelled = pool.submit(() -> call("POST", waves + "/waves/" + wave + "/cancel",
                    Map.of("notes", "Concurrent cancellation"), "\"4\"", "cancel-picking"));
            assertThat(cancelled.get().statusCode()).isEqualTo(409);
            assertThat(json(picked.get(), 200).getString("task_status")).isEqualTo("COMPLETED");
        }
        var fulfillment = json(call("GET", buyer.root() + "/lines?parent=" + order, null, null, null), 200).getJSONArray("items").getJSONObject(0);
        assertThat(fulfillment.getString("allocated_quantity")).isEqualTo("5");
        assertThat(fulfillment.getString("picked_quantity")).isEqualTo("5");
        assertThat(jdbc.queryForObject("SELECT sum(quantity) FROM inventory.inventory_balance WHERE tenant_id=?",
                java.math.BigDecimal.class, fixture.tenant())).isEqualByComparingTo("8");
        assertThat(jdbc.queryForObject("SELECT sum(allocatable_quantity) FROM inventory.position WHERE tenant_id=?",
                java.math.BigDecimal.class, fixture.tenant())).isEqualByComparingTo("3");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM picking.confirmation WHERE tenant_id=?", Long.class, fixture.tenant())).isEqualTo(2);
        long second = json(call("GET", execution + "/pick-confirmations?parent=" + ready.getLong("id"), null, null, null), 200)
                .getJSONArray("items").getJSONObject(0).getLong("id");
        String reverse = execution + "/pick-confirmations/" + second + "/reverse";
        var reversal = json(call("POST", reverse, Map.of("reason", "Return the unpacked confirmation to source"),
                "\"4\"", "return-pick"), 200);
        assertThat(reversal.getString("quantity")).isEqualTo("3");
        assertThat(json(call("GET", execution + "/wave-progress/" + wave, null, null, null), 200).getString("picked_quantity")).isEqualTo("2");
        json(call("POST", task + "/claim", null, "\"5\"", null), 200);
        json(call("POST", task + "/start", null, "\"6\"", null), 200);
        assertThat(json(call("POST", task + "/pick", scan, "\"7\"", "repick"), 200).getString("picked_quantity")).isEqualTo("5");
        verifyPack(fixture, stored.product(), execution, order, first.getLong("id"), false);
    }

    @Test
    void automationPicksAndRoutesThroughExistingScopedBusinessWorkflows() throws Exception {
        var stored = storeStock("8");
        var fixture = stored.fixture();
        var buyer = buyer(fixture, stored.product());
        String waves = wave(fixture);
        String execution = "/api/v1/execution/tenants/" + fixture.tenant() + "/warehouses/" + fixture.warehouse();
        String automation = automation(fixture);
        long buffer = catalog("/api/v1/warehouses/" + fixture.warehouse() + "/zones/" + fixture.zone() + "/locations", "BUFFER");
        json(call("PUT", execution + "/locations/" + buffer, Map.of("kind", "PICK_BUFFER", "capacity", "10",
                "hazmatAllowed", false, "active", true), "\"0\"", null), 200);
        master("/api/v1/master/tenants/" + fixture.tenant() + "/items/" + stored.product().item() + "/barcodes",
                Map.of("kind", "OTHER", "value", "SKU-BARCODE"));
        long strategy = strategy(waves, "PICK", "FIFO", "EACH"), policy = releasePolicy(waves, "PICK", false, true);
        long order = openDemand(buyer, "PICK-DEMAND", "5"), wave = manualWave(waves, "PICK", strategy, policy, order);
        readyWave(waves, wave);
        json(releaseWave(waves, wave, "release-pick", "\"2\""), 200);
        json(call("POST", execution + "/pick-containers", Map.of("code", "TOTE-1", "orderId", order, "locationId", buffer), null, "tote"), 200);
        var ready = json(call("GET", execution + "/tasks?parent=" + wave, null, null, null), 200).getJSONArray("items").getJSONObject(0);
        long taskId = ready.getLong("id");
        String task = execution + "/tasks/" + taskId;
        json(call("POST", task + "/claim", null, "\"0\"", null), 200);
        json(call("POST", task + "/start", null, "\"1\"", null), 200);
        var ptl = simulator(automation, "PTL-ONE", "PTL", fixture.zone(), stored.storage(), 120);
        var other = simulator(automation, "PTL-TWO", "PTL", fixture.zone(), stored.storage(), 120);
        assertThat(call("POST", automation + "/stations",
                Map.of("controllerId", ptl.controller(), "code", "INVALID", "zoneId", fixture.zone(), "locationId", Long.MAX_VALUE),
                null, null).statusCode()).isEqualTo(400);
        assertThat(call("POST", automation + "/addresses", Map.of("stationId", ptl.station(), "address", "ADDR"), null, null).statusCode())
                .isEqualTo(409);
        var fields = Map.of("taskId", taskId, "addressId", ptl.address());
        var assignment = json(call("POST", automation + "/ptl", fields, "\"2\"", "ptl-task"), 200);
        assertThat(json(call("POST", automation + "/ptl", fields, "\"2\"", "ptl-task"), 200).getLong("id"))
                .isEqualTo(assignment.getLong("id"));
        assertThat(json(call("GET", automation + "/ptl/" + assignment.getLong("id"), null, null, null), 200).getString("location_code"))
                .isEqualTo("STORAGE");
        var delivery = json(call("POST", ptl.url() + "/poll", Map.of("session", ptl.session()), null, null), 200).getJSONObject("command");
        assertThat(delivery.getString("quantity")).isEqualTo("5");
        var premature = deviceMessage(ptl, "PICK", delivery);
        premature.put("quantity", "2");
        assertThat(deviceEvent(ptl, premature, 422).getString("reason_code")).isEqualTo("UNEXPECTED_COMMAND_STATE");
        assertThat(deviceEvent(other, deviceMessage(other, "ACK", delivery), 422).getString("reason_code")).isEqualTo("COMMAND_NOT_ASSIGNED");
        deviceEvent(ptl, deviceMessage(ptl, "ACK", delivery), 200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM picking.confirmation WHERE tenant_id=?", Long.class, fixture.tenant()))
                .isZero();
        var over = deviceMessage(ptl, "PICK", delivery);
        over.put("quantity", "6");
        assertThat(deviceEvent(ptl, over, 422).getString("reason_code")).isEqualTo("PICK_QUANTITY_EXCEEDS_ASSIGNMENT");
        var valid = deviceMessage(ptl, "PICK", delivery);
        valid.put("quantity", "2");
        long event = deviceEvent(ptl, valid, 200).getLong("id");
        assertThat(deviceEvent(ptl, valid, 200).getBoolean("duplicate")).isTrue();
        var scan = new java.util.HashMap<String,Object>(Map.of("sourceLocation", "STORAGE", "sourceLpn", "INVENTORY-1",
                "tote", "TOTE-1", "item", "SKU-BARCODE"));
        String apply = automation + "/events/" + event + "/apply-pick";
        var applied = json(call("POST", apply, scan, null, null), 200);
        assertThat(json(call("POST", apply, scan, null, null), 200).getLong("id")).isEqualTo(applied.getLong("id"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM picking.confirmation WHERE tenant_id=?", Long.class, fixture.tenant())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT remaining_quantity FROM inventory.reservation WHERE id=?",
                java.math.BigDecimal.class, ready.getLong("reservation_id"))).isEqualByComparingTo("3");
        var noAck = simulator(automation, "PTL-NOACK", "PTL", fixture.zone(), stored.storage(), 120, 2);
        var noAckCommand = json(call("POST", automation + "/ptl", Map.of("taskId", taskId, "addressId", noAck.address()),
                "\"3\"", "no-ack"), 200);
        var missingDelivery = json(call("POST", noAck.url() + "/poll", Map.of("session", noAck.session()), null, null), 200)
                .getJSONObject("command");
        // Wait for the configured real deadline without simulating warehouse business data or command transitions.
        Thread.sleep(2200);
        json(call("POST", automation + "/diagnostics/sweep", null, null, null), 200);
        assertThat(deviceEvent(noAck, deviceMessage(noAck, "ACK", missingDelivery), 422).getString("reason_code"))
                .isEqualTo("UNEXPECTED_COMMAND_STATE");
        assertThat(json(call("POST", noAck.url() + "/poll", Map.of("session", noAck.session()), null, null), 200).isNull("command")).isTrue();
        assertThat(call("POST", automation + "/commands/" + noAckCommand.getLong("id") + "/cancel",
                null, "\"2\"", null).statusCode()).isEqualTo(409);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM automation.command_attempt WHERE command_id=?",
                Long.class, noAckCommand.getLong("id"))).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM automation.command WHERE id=?",
                String.class, noAckCommand.getLong("id"))).isEqualTo("OUTCOME_UNKNOWN");
        verifyAutomationIncident(fixture, "MISSING_ACK");
        scan.put("quantity", "3");
        json(call("POST", task + "/pick", scan, "\"3\"", "direct-pick"), 200);
        verifyPack(fixture, stored.product(), execution, order, applied.getLong("business_record_id"), true);
    }

    private record Sim(long controller, long station, long address, String url, String session) {}

    private static String automation(Fixture fixture) {
        return "/api/v1/automation/tenants/" + fixture.tenant() + "/warehouses/" + fixture.warehouse();
    }

    private Sim simulator(String base, String code, String kind, Long zone, Long location, int heartbeat) throws Exception {
        return simulator(base, code, kind, zone, location, heartbeat, 120);
    }

    private Sim simulator(String base, String code, String kind, Long zone, Long location, int heartbeat, int ack) throws Exception {
        long controller = json(call("POST", base + "/controllers", Map.of("code", code, "kind", kind, "status", "ENABLED",
                "heartbeatSeconds", heartbeat, "acknowledgementSeconds", ack, "queueSeconds", 120), null, null), 200).getLong("id");
        var mapping = new java.util.HashMap<String,Object>(Map.of("code", code, "controllerId", controller));
        if (zone != null) mapping.put("zoneId", zone);
        if (location != null) mapping.put("locationId", location);
        long station = json(call("POST", base + "/stations", mapping, null, null), 200).getLong("id");
        long address = json(call("POST", base + "/addresses", Map.of("stationId", station, "address", "ADDR"), null, null), 200).getLong("id");
        String url = base + "/simulator/" + controller;
        String session = java.util.UUID.randomUUID().toString();
        json(call("POST", url + "/connect", Map.of("session", session), null, null), 200);
        return new Sim(controller, station, address, url, session);
    }

    private Map<String,Object> deviceMessage(Sim simulator, String type, JSONObject delivery) throws Exception {
        var message = new java.util.HashMap<String,Object>(Map.of("messageId", java.util.UUID.randomUUID().toString(),
                "session", simulator.session(), "type", type));
        if (delivery != null) {
            message.put("commandId", delivery.getString("id"));
            message.put("addressId", delivery.getString("address_id"));
            message.put("correlationId", delivery.getString("correlation_id"));
        }
        return message;
    }

    private JSONObject deviceEvent(Sim simulator, Map<String,Object> message, int status) throws Exception {
        return json(call("POST", simulator.url() + "/events", message, null, null), status);
    }

    void verifyPack(Fixture fixture, Product product, String execution, long order, long confirmedPick, boolean automationRun) throws Exception {
        long station = catalog("/api/v1/warehouses/" + fixture.warehouse() + "/zones/" + fixture.zone() + "/locations", "STATION");
        json(call("PUT", execution + "/locations/" + station, Map.of("kind", "PACK_STATION", "capacity", "10",
                "hazmatAllowed", false, "active", true), "\"0\"", null), 200);
        master("/api/v1/master/tenants/" + fixture.tenant() + "/items/" + product.item() + "/dimensions",
                Map.of("kind", "EACH", "lengthMm", "10", "widthMm", "10", "heightMm", "10", "weightG", "10"));
        var shape = new java.util.HashMap<String, Object>(Map.of("code", "NARROW", "lengthMm", "5", "widthMm", "100",
                "heightMm", "100", "tareG", "10", "maxGrossG", "1000", "maxUtilization", "1", "hazmatAllowed", false, "active", true));
        json(call("PUT", execution + "/carton-types", shape, "\"0\"", null), 200);
        shape.putAll(Map.of("code", "GOOD", "lengthMm", "50", "widthMm", "20", "heightMm", "20"));
        long type = json(call("PUT", execution + "/carton-types", shape, "\"0\"", null), 200).getLong("id");
        long session = json(call("POST", execution + "/packing-sessions", Map.of("stationLocationId", station, "orderId", order),
                null, "start-packing"), 200).getLong("id");
        var plan = json(call("POST", execution + "/cartonization", Map.of("sessionId", session, "lines",
                List.of(Map.of("pickConfirmationId", confirmedPick, "quantity", "2", "packaging", "EACH"))), null, null), 200);
        assertThat(plan.getLong("recommended_type_id")).isEqualTo(type);
        assertThat(plan.getJSONArray("candidates").toString()).contains("DIMENSION_FIT");
        long carton = json(call("POST", execution + "/cartons", Map.of("code", "BOX-01", "sessionId", session, "cartonTypeId", type),
                null, "box"), 200).getLong("id");
        String box = execution + "/cartons/" + carton;
        var scan = new java.util.HashMap<String,Object>(Map.of("pickConfirmationId", confirmedPick, "tote", "TOTE-1",
                "item", "SKU-BARCODE", "quantity", "3", "packaging", "EACH"));
        assertThat(call("POST", box + "/pack", scan, "\"0\"", "bad-pack").statusCode()).isEqualTo(409);
        scan.put("quantity", "2");
        var packed = json(call("POST", box + "/pack", scan, "\"0\"", "pack"), 200);
        assertThat(json(call("POST", box + "/pack", scan, "\"0\"", "pack"), 200).getLong("id")).isEqualTo(packed.getLong("id"));
        var seal = Map.of("seal", "SEAL-01", "weightG", "32", "lengthMm", "52", "widthMm", "22", "heightMm", "22");
        assertThat(json(call("POST", box + "/seal", seal, "\"1\"", "seal"), 200).getString("status")).isEqualTo("SEALED");
        json(call("POST", box + "/reopen", Map.of("reason", "Verify pack reversal"), "\"2\"", "reopen"), 200);
        json(call("POST", box + "/contents/" + packed.getLong("id") + "/reverse", Map.of("reason", "Repack"),
                "\"3\"", "reverse-pack"), 200);
        json(call("POST", box + "/pack", scan, "\"4\"", "repack"), 200);
        json(call("POST", box + "/seal", seal, "\"5\"", "reseal"), 200);
        var label = json(call("POST", execution + "/labels", Map.of("cartonId", carton), null, "label"), 200);
        assertThat(label.getString("barcode")).isEqualTo("C-" + carton);
        assertThat(label.getString("svg")).contains("<svg", "<rect", "C-" + carton);
        String reprint = execution + "/labels/" + label.getLong("id") + "/reprint";
        assertThat(as(System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN"), "POST", reprint, Map.of("reason", "Denied"), null, "denied")
                .statusCode()).isEqualTo(403);
        assertThat(json(call("POST", reprint, Map.of("reason", "Replace internal label"), null, "replacement"), 200).getLong("generation_id"))
                .isNotEqualTo(label.getLong("generation_id"));
        assertThat(jdbc.queryForObject("SELECT sum(packed_quantity) FROM outbound.order_fulfillment WHERE tenant_id=?",
                java.math.BigDecimal.class, fixture.tenant())).isEqualByComparingTo("2");
        long staging = catalog("/api/v1/warehouses/" + fixture.warehouse() + "/zones/" + fixture.zone() + "/locations", "STAGE");
        json(call("PUT", execution + "/locations/" + staging, Map.of("kind", "STAGING", "capacity", "2",
                "hazmatAllowed", false, "active", true, "destinationCode", "SHIP"), "\"0\"", null), 200);
        var assignment = json(call("POST", execution + "/staging", Map.of("cartonId", carton, "destinationLocationId", staging),
                "\"6\"", "staging-assignment"), 200);
        assertThat(call("POST", box + "/reopen", Map.of("reason", "Reserved for staging"), "\"6\"", "reserved").statusCode()).isEqualTo(409);
        var stage = Map.of("carton", "C-" + carton, "destination", "STAGE");
        String confirm = execution + "/staging/" + assignment.getLong("id") + "/confirm";
        assertThat(json(call("POST", confirm, stage, "\"0\"", "stage"), 200).getString("status")).isEqualTo("CONFIRMED");
        assertThat(json(call("POST", confirm, stage, "\"0\"", "stage"), 200).getLong("id")).isEqualTo(assignment.getLong("id"));
        var monitor = json(call("GET", execution + "/wave-progress?q=PICK", null, null, null), 200).getJSONArray("items").getJSONObject(0);
        assertThat(monitor.getString("staged_quantity")).isEqualTo("2");
        assertThat(monitor.getString("picked_quantity")).isEqualTo("5");
        assertThat(monitor.getString("packed_quantity")).isEqualTo("2");
        if (automationRun) verifyAutomationCarton(fixture, carton, label.getLong("id"));
        assertThat(jdbc.queryForObject("SELECT sum(shipped_quantity) FROM outbound.order_fulfillment WHERE tenant_id=?",
                java.math.BigDecimal.class, fixture.tenant())).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT sum(quantity) FROM inventory.inventory_balance WHERE tenant_id=?",
                java.math.BigDecimal.class, fixture.tenant())).isEqualByComparingTo("8");
        assertThat(json(call("GET", execution + "/diagnostics?status=MISSING_EXECUTION_EVENT", null, null, null), 200)
                .getLong("totalElements")).isZero();
        try (var owner = DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"), System.getenv("WAREHOUSE_MIGRATION_USER"),
                System.getenv("WAREHOUSE_MIGRATION_PASSWORD"))) {
            assertThat(owner.getCatalog()).isEqualTo("warehouse_os_test");
            fault(owner, "DELETE FROM event.outbox_event WHERE tenant_id=? AND aggregate_id=? AND event_type='carton.staged'",
                    fixture.tenant(), carton);
        }
        assertThat(json(call("GET", execution + "/diagnostics?status=MISSING_EXECUTION_EVENT", null, null, null), 200)
                .getJSONArray("items").getJSONObject(0).getString("detail")).contains("carton.staged");
        var picks = json(call("GET", execution + "/pick-confirmations", null, null, null), 200).getJSONArray("items");
        long remainingPick = 0;
        for (int index=0;index<picks.length();index++) {
            var pick=picks.getJSONObject(index);
            if (pick.getLong("id")!=confirmedPick && "3".equals(pick.getString("quantity"))) remainingPick=pick.getLong("id");
        }
        assertThat(remainingPick).isPositive();
        long next = json(call("POST", execution + "/cartons", Map.of("code", "BOX-02", "sessionId", session, "cartonTypeId", type),
                null, "next-box"), 200).getLong("id");
        scan.put("pickConfirmationId", remainingPick);
        scan.put("quantity", "3");
        json(call("POST", execution + "/cartons/" + next + "/pack", scan, "\"0\"", "next-pack"), 200);
        json(call("POST", execution + "/cartons/" + next + "/seal",
                Map.of("seal","SEAL-02","weightG","42","lengthMm","52","widthMm","22","heightMm","22"), "\"1\"", "next-seal"), 200);
        long secondStage = catalog("/api/v1/warehouses/" + fixture.warehouse() + "/zones/" + fixture.zone() + "/locations", "STAGE2");
        json(call("PUT", execution + "/locations/" + secondStage, Map.of("kind","STAGING","capacity","3",
                "hazmatAllowed",false,"active",true,"destinationCode","SHIP"), "\"0\"", null), 200);
        long nextStage = json(call("POST", execution + "/staging", Map.of("cartonId",next,"destinationLocationId",secondStage),
                "\"2\"", "next-stage"), 200).getLong("id");
        json(call("POST", execution + "/staging/" + nextStage + "/confirm", Map.of("carton","C-" + next,"destination","STAGE2"),
                "\"0\"", "next-stage-confirm"), 200);
        verifyDispatch(fixture, order, monitor.getLong("id"), carton, next);
    }

    private void verifyAutomationCarton(Fixture fixture, long carton, long label) throws Exception {
        String base = automation(fixture);
        var scanner = simulator(base, "SCANNER", "CONVEYOR", null, null, 120);
        var sorter = simulator(base, "SORTER", "SORTER", null, null, 120);
        var printer = simulator(base, "PRINTER", "PRINTER", null, null, 120);
        var scan = deviceMessage(scanner, "CARTON_SCAN", null);
        scan.put("addressId", Long.toString(scanner.address()));
        scan.put("barcode", "UNKNOWN");
        assertThat(deviceEvent(scanner, scan, 422).getString("reason_code")).isEqualTo("UNKNOWN_CARTON");
        scan.put("messageId", java.util.UUID.randomUUID().toString());
        scan.put("barcode", "C-" + carton);
        assertThat(deviceEvent(scanner, scan, 422).getString("reason_code")).isEqualTo("INVALID_DESTINATION");
        verifyAutomationIncident(fixture, "INVALID_DESTINATION");
        json(call("POST", base + "/routes", Map.of("addressId", sorter.address(), "destinationCode", "STAGE"), null, null), 200);
        scan.put("messageId", java.util.UUID.randomUUID().toString());
        deviceEvent(scanner, scan, 200);
        assertThat(deviceEvent(scanner, scan, 200).getBoolean("duplicate")).isTrue();
        scan.put("messageId", java.util.UUID.randomUUID().toString());
        deviceEvent(scanner, scan, 200);
        var dispatched = json(call("POST", sorter.url() + "/poll", Map.of("session", sorter.session()), null, null), 200).getJSONObject("command");
        assertThat(dispatched.getString("destination")).isEqualTo("STAGE");
        deviceEvent(sorter, deviceMessage(sorter, "ACK", dispatched), 200);
        deviceEvent(sorter, deviceMessage(sorter, "SORTED", dispatched), 200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM automation.command WHERE tenant_id=? AND kind='SORT'",
                Long.class, fixture.tenant())).isEqualTo(1);
        var print = Map.of("labelId", label, "addressId", printer.address());
        long original = json(call("POST", base + "/prints", print, null, "initial-label"), 200).getLong("id");
        var printDelivery = json(call("POST", printer.url() + "/poll", Map.of("session", printer.session()), null, null), 200).getJSONObject("command");
        assertThat(printDelivery.getString("label_barcode")).isEqualTo("C-" + carton);
        deviceEvent(printer, deviceMessage(printer, "ACK", printDelivery), 200);
        deviceEvent(printer, deviceMessage(printer, "PRINT_FAILED", printDelivery), 200);
        verifyAutomationIncident(fixture, "PRINT_FAILED");
        long reprint = json(call("POST", base + "/prints", Map.of("labelId", label,
                "addressId", printer.address(), "reprintOf", original), null, "reprint"), 200).getLong("id");
        assertThat(reprint).isNotEqualTo(original);
        var replacement = json(call("POST", printer.url() + "/poll", Map.of("session", printer.session()), null, null), 200).getJSONObject("command");
        deviceEvent(printer, deviceMessage(printer, "ACK", replacement), 200);
        assertThat(jdbc.queryForObject("SELECT status FROM automation.command WHERE id=?", String.class, reprint)).isEqualTo("ACKNOWLEDGED");
    }

    @Test
    void automationDetectsStaleSessionsAndRejectsMalformedOrUnscopedMessages() throws Exception {
        var fixture = fixture();
        var unrelated = fixture();
        String base = automation(fixture);
        var simulator = simulator(base, "HEARTBEAT", "GENERIC", null, null, 2);
        assertThat(as(System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN"), "GET", base + "/controllers", null, null, null).statusCode()).isEqualTo(403);
        assertThat(call("POST", automation(unrelated) + "/simulator/" + simulator.controller() + "/poll",
                Map.of("session", simulator.session()), null, null).statusCode()).isEqualTo(404);
        var malformed = deviceMessage(simulator, "HEARTBEAT", null);
        malformed.put("unexpected", "arbitrary untrusted field");
        assertThat(deviceEvent(simulator, malformed, 422).getString("reason_code")).isEqualTo("MALFORMED_MESSAGE");
        deviceEvent(simulator, deviceMessage(simulator, "HEARTBEAT", null), 200);
        Thread.sleep(4200);
        assertThat(json(call("POST", simulator.url() + "/poll", Map.of("session", simulator.session()), null, null), 200)
                .getString("status")).isEqualTo("HEARTBEAT_REQUIRED");
        verifyAutomationIncident(fixture, "STALE_HEARTBEAT");
        String fresh = UUID.randomUUID().toString();
        json(call("POST", simulator.url() + "/connect", Map.of("session", fresh), null, null), 200);
        assertThat(deviceEvent(simulator, deviceMessage(simulator, "HEARTBEAT", null), 422).getString("reason_code")).isEqualTo("UNKNOWN_SESSION");
        var recovered = new Sim(simulator.controller(), simulator.station(), simulator.address(), simulator.url(), fresh);
        deviceEvent(recovered, deviceMessage(recovered, "HEARTBEAT", null), 200);
        assertThat(jdbc.queryForObject("SELECT connection_status FROM automation.controller_status WHERE id=?",
                String.class, recovered.controller())).isEqualTo("CONNECTED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM automation.heartbeat_history WHERE controller_id=?",
                Long.class, recovered.controller())).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT has_table_privilege(current_user,'automation.device_event','UPDATE')
                    OR has_table_privilege(current_user,'automation.command_history','DELETE')
                """, Boolean.class)).isFalse();
    }

    private void verifyAutomationIncident(Fixture fixture, String code) throws Exception {
        long id = jdbc.queryForObject("SELECT id FROM automation.exception WHERE tenant_id=? AND code=? ORDER BY id DESC LIMIT 1",
                Long.class, fixture.tenant(), code);
        supportScenario(fixture, "AUTOMATION", "AUTOMATION_FINDING", id, code);
    }

    @Test
    void automationRecoversAnOutstandingDeliveryAfterGatewayRestart() throws Exception {
        var stored = storeStock("3");
        var fixture = stored.fixture();
        var buyer = buyer(fixture, stored.product());
        String waves = wave(fixture);
        long strategy = strategy(waves, "RESTART", "FIFO", "EACH");
        long policy = releasePolicy(waves, "RESTART", false, true);
        long wave = manualWave(waves, "RESTART", strategy, policy, openDemand(buyer, "RESTART-DEMAND", "2"));
        readyWave(waves, wave);
        json(releaseWave(waves, wave, "release-restart", "\"2\""), 200);
        String execution = "/api/v1/execution/tenants/" + fixture.tenant() + "/warehouses/" + fixture.warehouse();
        long task = json(call("GET", execution + "/tasks?parent=" + wave, null, null, null), 200)
                .getJSONArray("items").getJSONObject(0).getLong("id");
        long label = json(call("POST", execution + "/labels", Map.of("taskId", task), null, "restart-label"), 200).getLong("id");
        String automation = automation(fixture);
        var printer = simulator(automation, "RESTART-PRINTER", "PRINTER", null, null, 300);
        long id = json(call("POST", automation + "/prints", Map.of("labelId", label, "addressId", printer.address()),
                null, "restart-print"), 200).getLong("id");
        int original = port;
        try {
            JSONObject pending;
            try (var before = freshGateway()) {
                port = before.getWebServer().getPort();
                pending = json(call("POST", printer.url() + "/poll", Map.of("session", printer.session()), null, null), 200)
                        .getJSONObject("command");
                assertThat(pending.getLong("id")).isEqualTo(id);
                assertThat(jdbc.queryForObject("SELECT status FROM automation.command WHERE id=?", String.class,id))
                        .isEqualTo("DISPATCHED");
            }
            try (var after = freshGateway()) {
                port = after.getWebServer().getPort();
                assertThat(json(call("POST", printer.url() + "/poll", Map.of("session", printer.session()), null, null), 200)
                        .isNull("command")).isTrue();
                deviceEvent(printer, deviceMessage(printer, "ACK", pending), 200);
                assertThat(jdbc.queryForObject("SELECT status FROM automation.command WHERE id=?", String.class,id))
                        .isEqualTo("ACKNOWLEDGED");
                assertThat(jdbc.queryForObject("SELECT count(*) FROM automation.command_attempt WHERE command_id=?", Long.class,id))
                        .isEqualTo(1);
            }
        } finally {
            port = original;
        }
    }

    private org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext freshGateway() {
        return (org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext)
                new org.springframework.boot.builder.SpringApplicationBuilder(WarehouseOsApplication.class).profiles("local")
                    .run("--server.port=0", "--spring.flyway.enabled=false", "--warehouse.operations.worker-enabled=false",
                            "--spring.datasource.hikari.minimum-idle=0", "--spring.datasource.hikari.maximum-pool-size=2");
    }

    private record LoadingSlot(long id, String trailer, String dock) {}

    private LoadingSlot loadingSlot(Fixture fixture, String root, long carrier, long gate, String suffix, int weight,
            String start, String end) throws Exception {
        String trailer = "TRAILER-" + suffix, dock = "DOCK-" + suffix;
        long dockId = location(fixture, dock, "DOCK", null);
        long trailerId = json(call("POST", root + "/trailers", Map.of("code",trailer,"carrierId",carrier,"equipment","DRY",
                "maxWeightG",weight,"maxVolumeMm3",1_000_000_000,"lengthMm",1000,"widthMm",1000,"heightMm",1000,
                "hazmatAllowed",false,"palletAllowed",true), null, null), 200).getLong("id");
        long visit = json(call("POST", root + "/visits", Map.of("trailerId",trailerId,"gateId",gate), null, "arrive-" + suffix), 200).getLong("id");
        long slot = json(call("POST", root + "/appointments",
                Map.of("visitId",visit,"dockLocationId",dockId,"startsAt",start,"endsAt",end), null, null), 200).getLong("id");
        assertThat(call("POST", fixture.path() + "/appointments",
                Map.of("trailerReference","IN-" + suffix,"dockLocationId",dockId,"startsAt",start,"endsAt",end), null, null)
                .statusCode()).isEqualTo(409);
        json(call("POST", root + "/appointments/" + slot + "/activate", null, "\"0\"", null), 200);
        return new LoadingSlot(slot,trailer,dock);
    }

    private void verifyDispatch(Fixture fixture, long order, long wave, long first, long next) throws Exception {
        long tenant=fixture.tenant(), warehouse=fixture.warehouse();
        String root="/api/v1/shipping/tenants/" + tenant + "/warehouses/" + warehouse;
        String outbound="/api/v1/outbound/tenants/" + tenant + "/warehouses/" + warehouse;
        var outboundPolicy=Map.ofEntries(Map.entry("timeZone","UTC"),Map.entry("planningDays",7),
                Map.entry("requireRoute",false),Map.entry("maxPriorityRank",4),Map.entry("lateShipAction","WARN"),
                Map.entry("allowPartial",true),Map.entry("shortageAction","BACKORDER"),Map.entry("allowSplit",true),
                Map.entry("allowBackorder",true),Map.entry("ageWarningDays",7));
        json(call("PUT",outbound + "/policy",outboundPolicy,"\"0\"",null),200);
        json(call("PUT", root + "/policies", Map.of("allowPartial",true,"requireSeal",true,"requireManifest",true), "\"0\"", null), 200);
        long carrier=master("/api/v1/master/tenants/" + tenant + "/carriers", Map.of("code","HAUL","name","Local Hauler"));
        long gateLocation=catalog("/api/v1/warehouses/" + warehouse + "/zones/" + fixture.zone() + "/locations","SHIP-GATE");
        long gate=json(call("PUT",root + "/gates/" + gateLocation,Map.of("active",true),"\"0\"",null),200).getLong("id");
        var timestamp=java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC);
        var start=timestamp.minusSeconds(3);
        if (!start.toLocalDate().equals(timestamp.toLocalDate())) start=timestamp.toLocalDate().atStartOfDay().atOffset(java.time.ZoneOffset.UTC);
        String starts=start.toString(), ends=timestamp.plusMinutes(20).toString();
        var small=loadingSlot(fixture,root,carrier,gate,"SMALL",30,starts,ends);
        var left=loadingSlot(fixture,root,carrier,gate,"LEFT",100_000,starts,ends);
        var right=loadingSlot(fixture,root,carrier,gate,"RIGHT",100_000,starts,ends);
        var input=Map.of("code","OUT-SHIP","carrierId",carrier,"cartonIds",List.of(first,next),"startsAt",starts,"endsAt",ends,"allowPartial",true);
        long ship=json(call("POST",root + "/shipments",input,null,"shipment-one"),200).getLong("id");
        assertThat(json(call("POST",root + "/shipments",input,null,"shipment-one"),200).getLong("id")).isEqualTo(ship);
        assertThat(call("POST",root + "/shipments",input,null,"different-shipment").statusCode()).isEqualTo(409);
        assertThat(call("POST",root + "/loads",Map.of("code","TOO-SMALL","appointmentId",small.id(),"shipmentIds",List.of(ship)),
                null,"capacity").statusCode()).isEqualTo(409);
        LoadingSlot active, alternate;
        JSONObject created;
        try (var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var a=pool.submit(() -> call("POST",root + "/loads",Map.of("code","LOAD-L","appointmentId",left.id(),
                    "shipmentIds",List.of(ship)),null,"load-left"));
            var b=pool.submit(() -> call("POST",root + "/loads",Map.of("code","LOAD-R","appointmentId",right.id(),
                    "shipmentIds",List.of(ship)),null,"load-right"));
            var l=a.get();
            var r=b.get();
            assertThat(List.of(l.statusCode(),r.statusCode())).containsExactlyInAnyOrder(200,409);
            active=l.statusCode()==200?left:right;
            alternate=l.statusCode()==200?right:left;
            created=json(l.statusCode()==200?l:r,200);
        }
        long load=created.getLong("id");
        String batch=root + "/loads/" + load;
        String shipment=root + "/shipments/" + ship;
        var changedShippingPolicy=Map.of("allowPartial",false,"requireSeal",true,"requireManifest",true);
        assertThat(call("PUT",root + "/policies",changedShippingPolicy,"\"1\"",null).statusCode()).isEqualTo(409);
        assertThat(call("PUT",outbound + "/policy",outboundPolicy,"\"1\"",null).statusCode()).isEqualTo(409);
        String administration="/api/v1/administration/tenants/"+tenant+"/warehouses/"+warehouse+"/policies";
        String drafts=administration+"/SHIPPING/drafts";
        long draftId=json(call("POST",drafts,changedShippingPolicy,"\"1\"",null),201).getLong("id");
        String draft=drafts+"/"+draftId;
        assertThat(json(call("POST",draft+"/validate",null,"\"0\"",null),200).getString("status")).isEqualTo("VALIDATED");
        assertThat(call("POST",draft+"/activate",null,"\"1\"",null).statusCode()).isEqualTo(409);
        assertThat(json(call("GET",draft,null,null,null),200).getLong("version")).isEqualTo(1);
        var missing=json(call("POST",batch + "/verify",null,revision(batch),null),200);
        assertThat(missing.getBoolean("passed")).isFalse();
        assertThat(call("POST",batch + "/close",Map.of("verificationId",missing.getLong("id"),"seal","TR-SEAL"),
                revision(batch),"missing").statusCode()).isEqualTo(409);
        String loadingIncident=supportScenario(fixture, "LOADING", "LOAD", load, "CLOSURE_VERIFICATION_FAILED");
        assertThat(call("POST",batch + "/rf/load", Map.of("trailer","WRONG","dock",active.dock(),"carton","C-" + first),
                revision(batch),"wrong-trailer").statusCode()).isEqualTo(400);
        assertThat(call("POST",batch + "/rf/load", Map.of("trailer",active.trailer(),"dock",active.dock(),"carton","WRONG"),
                revision(batch),"wrong-carton").statusCode()).isEqualTo(400);
        var scan=Map.of("trailer",active.trailer(),"dock",active.dock(),"carton","C-" + first);
        String revision=revision(batch);
        var accepted=json(call("POST",batch + "/rf/load",scan,revision,"first-load"),200);
        assertThat(json(call("POST",batch + "/rf/load",scan,revision,"first-load"),200).getLong("id")).isEqualTo(accepted.getLong("id"));
        assertThat(call("POST",batch + "/rf/load",scan,revision(batch),"duplicate-scan").statusCode()).isEqualTo(409);
        json(call("POST",batch + "/rf/unload",Map.of("trailer",active.trailer(),"dock",active.dock(),"carton","C-" + first,
                "reason","Reload from staging"),revision(batch),"unload"),200);
        json(call("POST",batch + "/rf/load",scan,revision(batch),"reload"),200);
        var assignments=json(call("GET",root + "/load-assignments?parent=" + load,null,null,null),200).getJSONArray("items");
        long remove=0;
        for (int index=0;index<assignments.length();index++) {
            var assignment=assignments.getJSONObject(index);
            if (assignment.getLong("carton_id")==next) remove=assignment.getLong("id");
        }
        assertThat(remove).isPositive();
        json(call("POST",batch + "/short",Map.of("assignmentId",remove,"reason","Release the delayed carton into a later shipment"),
                revision(batch),"short"),200);
        assertStock(fixture,"8");
        var issue=json(call("POST",batch + "/exceptions",Map.of("code","DAMAGED","description","Damage inspection required"),
                revision(batch),null),200);
        assertThat(json(call("POST",batch + "/verify",null,revision(batch),null),200).getBoolean("passed")).isFalse();
        json(call("POST",root + "/exceptions/" + issue.getLong("id") + "/resolve",Map.of("reason","Inspected and cleared"),
                "\"0\"",null),200);
        closeForDispatch(batch,"FIRST-CLOSE","before-reopen");
        assertThat(call("POST",batch + "/rf/unload",Map.of("trailer",active.trailer(),"dock",active.dock(),"carton","C-" + first,
                "reason","Trailer is closed"),revision(batch),"closed-unload").statusCode()).isEqualTo(409);
        json(call("POST",batch + "/reopen",Map.of("reason","Supervisor inspected the closure"),revision(batch),"reopen"),200);
        closeForDispatch(batch,"TR-SEAL","first");
        verifySupport(loadingIncident);
        assertThat(call("POST",batch + "/dispatch",Map.of("gateId",gate,"seal","TR-SEAL"),revision(batch),"too-early")
                .statusCode()).isEqualTo(409);
        assertThat(as(System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN"),"POST",shipment + "/confirm",Map.of("confirmed",true),
                revision(shipment),"denied").statusCode()).isEqualTo(403);
        assertThat(call("GET","/api/v1/shipping/tenants/" + tenant + "/warehouses/" + Long.MAX_VALUE + "/loads",null,null,null)
                .statusCode()).isIn(403,404);
        assertThat(call("GET","/api/v1/shipping/tenants/" + Long.MAX_VALUE + "/warehouses/" + warehouse + "/loads",null,null,null)
                .statusCode()).isIn(403,404);
        try (var owner=DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"),System.getenv("WAREHOUSE_MIGRATION_USER"),
                System.getenv("WAREHOUSE_MIGRATION_PASSWORD"))) {
            assertThat(owner.getCatalog()).isEqualTo("warehouse_os_test");
            fault(owner,"UPDATE outbound.order_fulfillment SET shipped_quantity=1 WHERE tenant_id=? AND order_id=?",tenant,order);
            try {
                assertThat(json(call("GET",root + "/diagnostics?status=SHIPPED_WITHOUT_DEDUCTION",null,null,null),200)
                        .getLong("totalElements")).isEqualTo(1);
                assertThat(call("POST",shipment + "/confirm",Map.of("confirmed",true),revision(shipment),"forced-rollback")
                        .statusCode()).isEqualTo(409);
                assertStock(fixture,"8");
                assertThat(jdbc.queryForObject("SELECT count(*) FROM shipping.confirmation WHERE tenant_id=?",Long.class,tenant)).isZero();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory.inventory_transaction WHERE tenant_id=? AND action='SHIP'",
                        Long.class,tenant)).isZero();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM event.outbox_event WHERE tenant_id=? AND event_type='shipment.confirmed'",
                        Long.class,tenant)).isZero();
            } finally {
                fault(owner,"UPDATE outbound.order_fulfillment SET shipped_quantity=0 WHERE tenant_id=? AND order_id=?",tenant,order);
            }
        }
        String shipRevision=revision(shipment);
        try (var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var firstRequest=pool.submit(() -> call("POST",shipment + "/confirm",Map.of("confirmed",true),shipRevision,"confirm-first"));
            var retryRequest=pool.submit(() -> call("POST",shipment + "/confirm",Map.of("confirmed",true),shipRevision,"confirm-first"));
            assertThat(json(firstRequest.get(),200).getLong("id")).isEqualTo(json(retryRequest.get(),200).getLong("id"));
        }
        assertThat(call("POST",shipment + "/confirm",Map.of("confirmed",true),shipRevision,"different-key").statusCode()).isEqualTo(412);
        assertStock(fixture,"6");
        if (System.getenv("WAREHOUSE_COPILOT_ENGINE_PORT") != null) {
            var observed=json(call("POST",prediction(fixture)+"/shipments/"+ship,Map.of("workers",2,"unitsPerHour",45,"tasksPerHour",28),null,null),200);
            assertThat(observed.getJSONObject("evidence").getJSONObject("result").getString("risk")).isEqualTo("CONFIRMED_SHIPPED");
            shipmentDeliveryIncident(fixture, ship);
        }
        assertThat(json(call("GET",root + "/order-progress/" + order,null,null,null),200).getString("status")).isEqualTo("PARTIALLY_SHIPPED");
        assertThat(jdbc.queryForObject("SELECT status FROM wave.wave_header WHERE id=?",String.class,wave)).isEqualTo("RELEASED");
        assertThat(call("POST",batch + "/reopen",Map.of("reason","Already shipped"),revision(batch),"reopen-shipped").statusCode()).isEqualTo(409);
        assertThat(json(call("GET",root + "/diagnostics?status=CONFIRMED_WITHOUT_DISPATCH",null,null,null),200)
                .getLong("totalElements")).isEqualTo(1);
        dispatch(root,batch,load,gate,"TR-SEAL","first");
        assertStock(fixture,"6");

        long second=json(call("POST",root + "/shipments",Map.of("code","OUT-FINAL","carrierId",carrier,"cartonIds",List.of(next),
                "startsAt",starts,"endsAt",ends,"allowPartial",false),null,"second-ship"),200).getLong("id");
        long nextLoad=json(call("POST",root + "/loads",Map.of("code","LOAD-FINAL","appointmentId",alternate.id(),
                "rule",Map.of("destination","SHIP","serviceLevel","STANDARD","maxShipments",10)),null,"rule-load"),200).getLong("id");
        String nextBatch=root + "/loads/" + nextLoad;
        json(call("POST",nextBatch + "/rf/load",Map.of("trailer",alternate.trailer(),"dock",alternate.dock(),"carton","C-" + next),
                revision(nextBatch),"load-final"),200);
        closeForDispatch(nextBatch,"FINAL-SEAL","final");
        var finalShip=root + "/shipments/" + second;
        json(call("POST",finalShip + "/confirm",Map.of("confirmed",true),revision(finalShip),"confirm-final"),200);
        dispatch(root,nextBatch,nextLoad,gate,"FINAL-SEAL","final");
        for (String kind : List.of("CARTON_MANIFEST","PACKING_LIST","SHIPMENT_SUMMARY","DISPATCH_SUMMARY","BILL_OF_LADING_DRAFT")) {
            var document=json(call("POST",root + "/documents",Map.of("loadId",nextLoad,"documentType",kind),null,kind),200);
            assertThat(document.getString("document_type")).isEqualTo(kind);
            assertThat(document.getString("content")).contains("LOAD-FINAL","FINAL-SEAL","OUT-FINAL");
        }
        assertStock(fixture,"3");
        assertThat(json(call("GET",root + "/order-progress/" + order,null,null,null),200).getString("status")).isEqualTo("SHIPPED");
        assertThat(jdbc.queryForObject("SELECT status FROM wave.wave_header WHERE id=?",String.class,wave)).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM wave.order_commitment WHERE tenant_id=? AND active",Long.class,tenant)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory.reservation WHERE tenant_id=? AND status='ACTIVE'",Long.class,tenant)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM shipping.confirmation s JOIN audit.audit_event a
                  ON a.tenant_id=s.tenant_id AND a.warehouse_id=s.warehouse_id AND a.correlation_id=s.correlation_id
                  AND a.action='CONFIRM' AND a.entity_type='shipment' AND a.actor_id=s.actor_id
                JOIN event.outbox_event e ON e.tenant_id=s.tenant_id AND e.warehouse_id=s.warehouse_id
                  AND e.correlation_id=s.correlation_id AND e.aggregate_id=s.shipment_id AND e.event_type='shipment.confirmed'
                WHERE s.tenant_id=?
                """,Long.class,tenant)).isEqualTo(2);
        assertThat(json(call("GET",root + "/diagnostics",null,null,null),200).getLong("totalElements")).isZero();
        String execution="/api/v1/execution/tenants/" + tenant + "/warehouses/" + warehouse;
        assertThat(json(call("GET",execution + "/diagnostics?parent=" + wave + "&status=INCONSISTENT_WAVE_COUNTERS",
                null,null,null),200).getLong("totalElements")).isZero();
        assertThat(json(call("GET",execution + "/diagnostics?parent=" + wave + "&status=MISSING_EXECUTION_EVENT",
                null,null,null),200).getJSONArray("items").toString()).contains("carton.staged");
        assertThat(json(call("POST",draft+"/activate",null,"\"1\"",null),200).getLong("installed_revision")).isEqualTo(2);
        assertThat(json(call("PUT",outbound + "/policy",outboundPolicy,"\"1\"",null),200).getLong("revision")).isEqualTo(2);
        var versions=json(call("GET",administration+"/SHIPPING",null,null,null),200).getJSONArray("items");
        assertThat(versions.length()).isEqualTo(2);
        assertThat(versions.getJSONObject(0).getLong("revision")).isEqualTo(2);
        assertThat(versions.getJSONObject(0).getBoolean("current_revision")).isTrue();
        assertThat(versions.getJSONObject(1).getBoolean("current_revision")).isFalse();
    }

    private String revision(String path) throws Exception {
        return "\"" + json(call("GET",path,null,null,null),200).getLong("version") + "\"";
    }

    private void assertStock(Fixture fixture,String quantity) {
        assertThat(jdbc.queryForObject("SELECT sum(quantity) FROM inventory.inventory_balance WHERE tenant_id=?",
                java.math.BigDecimal.class,fixture.tenant())).isEqualByComparingTo(quantity);
    }

    private void closeForDispatch(String load,String seal,String key) throws Exception {
        var verification=json(call("POST",load + "/verify",null,revision(load),null),200);
        assertThat(verification.getBoolean("passed")).as(verification.toString()).isTrue();
        json(call("POST",load + "/close",Map.of("verificationId",verification.getLong("id"),"seal",seal),
                revision(load),"close-" + key),200);
    }

    private void dispatch(String root,String load,long id,long gate,String seal,String key) throws Exception {
        assertThat(call("POST",load + "/dispatch",Map.of("gateId",gate,"seal",seal),revision(load),"no-manifest-" + key)
                .statusCode()).isEqualTo(409);
        assertThat(json(call("POST",root + "/documents",Map.of("loadId",id,"documentType","LOAD_MANIFEST"),null,"manifest-" + key),
                200).getString("content")).contains("load manifest","Seal " + seal);
        json(call("POST",load + "/dispatch",Map.of("gateId",gate,"seal",seal),revision(load),"dispatch-" + key),200);
        assertThat(json(call("GET",load,null,null,null),200).getString("status")).isEqualTo("DISPATCHED");
    }

    @Test
    void resolvesShortPicksThroughScopedBackordersAndProtectsSuspectStock() throws Exception {
        var stored = storeStock("8");
        var fixture = stored.fixture();
        var buyer = buyer(fixture, stored.product());
        String waves = wave(fixture);
        String execution = "/api/v1/execution/tenants/" + fixture.tenant() + "/warehouses/" + fixture.warehouse();
        long strategy = strategy(waves, "SHORT", "FIFO", "EACH"), policy = releasePolicy(waves, "SHORT", false, true);
        long order = openDemand(buyer, "SHORT-DEMAND", "5"), wave = manualWave(waves, "SHORT", strategy, policy, order);
        readyWave(waves, wave);
        json(releaseWave(waves, wave, "release-short", "\"2\""), 200);
        var task = json(call("GET", execution + "/tasks?parent=" + wave, null, null, null), 200).getJSONArray("items").getJSONObject(0);
        String endpoint = execution + "/tasks/" + task.getLong("id");
        json(call("POST", endpoint + "/claim", null, "\"0\"", null), 200);
        json(call("POST", endpoint + "/start", null, "\"1\"", null), 200);
        var report = json(call("POST", endpoint + "/short", Map.of("reason", "MISSING_STOCK", "description", "Supervisor recount requested"),
                "\"2\"", "report"), 200);
        assertThat(report.getString("quantity")).isEqualTo("5");
        long backorder = reason(fixture, "OTHER", "SHORT-BACKORDER"), hold = reason(fixture, "HOLD", "SHORT-HOLD");
        String resolve = execution + "/short-picks/" + report.getLong("id") + "/resolve";
        assertThat(call("POST", resolve, Map.of("action", "BACKORDER", "backorderReasonId", backorder, "notes", "Review discrepancy"),
                "\"0\"", "unsafe").statusCode()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT status FROM inventory.reservation WHERE id=?", String.class, task.getLong("reservation_id")))
                .isEqualTo("ACTIVE");
        json(call("POST", resolve, Map.of("action", "BACKORDER", "backorderReasonId", backorder, "holdReasonId", hold,
                "notes", "Protect stock pending review"), "\"0\"", "backorder"), 200);
        var stock = json(call("GET", inventory(fixture) + "/details/" + stored.balance(), null, null, null), 200);
        assertThat(stock.getString("quantity")).isEqualTo("8");
        assertThat(stock.getString("held_quantity")).isEqualTo("5");
        assertThat(stock.getString("reserved_quantity")).isEqualTo("0");
        var fulfillment = json(call("GET", buyer.root() + "/lines?parent=" + order, null, null, null), 200).getJSONArray("items").getJSONObject(0);
        assertThat(fulfillment.getString("allocated_quantity")).isEqualTo("0");
        assertThat(fulfillment.getString("picked_quantity")).isEqualTo("0");
        assertThat(json(call("GET", buyer.root() + "/backorders?parent=" + order, null, null, null), 200).toString()).contains("OPEN");
    }

    @Test
    void linksARealRecountAndRecoversShortPicksThroughReallocationAndReplenishment() throws Exception {
        var stock = storeStock("16");
        var fixture = stock.fixture();
        var buyer = buyer(fixture, stock.product());
        String inventory = inventory(fixture), waves = wave(fixture), execution = execution(fixture);
        long alternate = location(fixture, "ALTERNATE", "STORAGE", "20");
        long face = location(fixture, "RECOVERY-FACE", "STORAGE", "6");
        json(call("PUT", waves + "/pick-locations/" + face, Map.of("pickFace", true, "strategyPriority", 1), "\"0\"", null), 200);
        var move = json(call("POST", inventory + "/movements", Map.of("balanceId", stock.balance(), "quantity", "8",
                "splitLpnCode", "ALT-LPN", "destinationLocationId", alternate), null, "alternate-stock"), 200);
        String movement = inventory + "/movements/" + move.getLong("id");
        json(call("POST", movement + "/start", null, "\"0\"", null), 200);
        json(call("POST", movement + "/confirm", Map.of("lpn", "INVENTORY-1", "destination", "ALTERNATE"), "\"1\"", null), 200);
        long replacement = jdbc.queryForObject("SELECT id FROM inventory.position WHERE tenant_id=? AND lpn_code='ALT-LPN'", Long.class, fixture.tenant());
        long order = openDemand(buyer, "RECOVERY-DEMAND", "5");
        long wave = manualWave(waves, "RECOVERY", strategy(waves, "RECOVERY", "FIFO", "EACH"),
                releasePolicy(waves, "RECOVERY", false, true), order);
        readyWave(waves, wave);
        json(releaseWave(waves, wave, "release-recovery", "\"2\""), 200);
        var task = json(call("GET", execution + "/tasks?parent=" + wave, null, null, null), 200).getJSONArray("items").getJSONObject(0);
        String work = execution + "/tasks/" + task.getLong("id");
        var issue = Map.of("reason", "WRONG_LOCATION", "description", "Verify source before retry");
        json(call("POST", work + "/claim", null, "\"0\"", null), 200);
        json(call("POST", work + "/start", null, "\"1\"", null), 200);
        long first = json(call("POST", work + "/short", issue, "\"2\"", "report-count"), 200).getLong("id");
        long count = json(call("POST", inventory + "/count-plans", Map.of("code", "RECOVERY-COUNT", "kind", "CYCLE",
                "itemId", stock.product().item(), "locationIds", List.of(stock.storage())), null, null), 200).getLong("id");
        String countPlan = inventory + "/count-plans/" + count;
        json(call("POST", countPlan + "/open", null, "\"0\"", null), 200);
        String resolution = execution + "/short-picks/" + first + "/resolve";
        json(call("POST", resolution, Map.of("action", "RECOUNT", "referenceId", count, "notes", "Count exact source"),
                "\"0\"", "count-link"), 200);
        assertThat(call("POST", resolution, Map.of("action", "RETRY", "notes", "Pending count"), "\"1\"", "locked").statusCode()).isEqualTo(409);
        var counting = json(call("GET", inventory + "/count-tasks", null, null, null), 200).getJSONArray("items").getJSONObject(0);
        String countTask = inventory + "/count-tasks/" + counting.getLong("id");
        json(call("POST", countTask + "/start", null, "\"0\"", null), 200);
        json(call("POST", countTask + "/submit", Map.of("location", "STORAGE", "lpn", "INVENTORY-1", "quantity", "8"),
                "\"1\"", "count-confirm"), 200);
        json(call("POST", countPlan + "/complete", null, "\"1\"", null), 200);
        json(call("POST", resolution, Map.of("action", "RETRY", "notes", "Count found the stock"), "\"1\"", "retry"), 200);
        json(call("POST", work + "/claim", null, "\"4\"", null), 200);
        json(call("POST", work + "/start", null, "\"5\"", null), 200);
        long second = json(call("POST", work + "/short", Map.of("reason", "DAMAGED", "description", "Inspect the original pallet"),
                "\"6\"", "report-damage"), 200).getLong("id");
        long hold = reason(fixture, "HOLD", "RECOVERY-PROTECT");
        json(call("POST", execution + "/short-picks/" + second + "/resolve", Map.of("action", "REALLOCATE", "referenceId", replacement,
                "holdReasonId", hold, "notes", "Use alternate stock and protect the original"), "\"0\"", "replacement"), 200);
        assertThat(json(call("GET", work, null, null, null), 200).getString("source_lpn")).isEqualTo("ALT-LPN");
        json(call("POST", work + "/claim", null, "\"8\"", null), 200);
        json(call("POST", work + "/start", null, "\"9\"", null), 200);
        long third = json(call("POST", work + "/short", issue, "\"10\"", "report-face"), 200).getLong("id");
        json(call("POST", execution + "/short-picks/" + third + "/resolve", Map.of("action", "REPLENISH", "referenceId", face,
                "notes", "Transfer the alternate reserve to the active pick face"), "\"0\"", "recovery-replenish"), 200);
        var request = json(call("GET", execution + "/replenishment?status=PLANNED", null, null, null), 200).getJSONArray("items").getJSONObject(0);
        String refill = execution + "/tasks/" + request.getLong("task_id");
        json(call("POST", refill + "/claim", null, "\"0\"", null), 200);
        json(call("POST", refill + "/start", null, "\"1\"", null), 200);
        json(call("POST", execution + "/replenishment/" + request.getLong("id") + "/confirm", Map.of("sourceLocation", "ALTERNATE",
                "sourceLpn", "ALT-LPN", "destination", "RECOVERY-FACE", "destinationLpn", "RECOVERY-LPN"), "\"0\"", "confirmed"), 200);
        assertThat(json(call("GET", work, null, null, null), 200).getString("source_lpn")).isEqualTo("RECOVERY-LPN");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory.reservation WHERE tenant_id=?", Long.class, fixture.tenant())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT sum(quantity) FROM inventory.inventory_balance WHERE tenant_id=?",
                java.math.BigDecimal.class, fixture.tenant())).isEqualByComparingTo("16");
    }

    DemandFixture outbound() throws Exception {
        var fixture = fixture();
        var product = product(fixture,false,false);
        return buyer(fixture,product);
    }

    DemandFixture buyer(Fixture fixture, Product product) throws Exception {
        String master = "/api/v1/master/tenants/"+fixture.tenant();
        long address = master(master+"/addresses",Map.of("code","SHIP","name","Shipping address","line1","11 Market Street",
                "city","Pune","countryCode","IN"));
        master(master+"/customers",Map.of("code","BUYER","name","Customer","addressId",address));
        return new DemandFixture(fixture,product,outbound(fixture));
    }

    String outbound(Fixture fixture) {
        return "/api/v1/outbound/tenants/"+fixture.tenant()+"/warehouses/"+fixture.warehouse();
    }

    Map<String,Object> header(String priority) {
        var day = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        return new java.util.LinkedHashMap<>(Map.of("type","CUSTOMER","priority",priority,"serviceLevel","STANDARD",
                "customer","BUYER","destination","SHIP","requestedShipDate",day.toString(),"lateShipDate",day.plusDays(2).toString()));
    }

    Map<String,Object> demand(String field,String ref,String item,String uom,String quantity) {
        return Map.of(field,ref,"header",header("NORMAL"),"lines",List.of(
                Map.of("lineReference","001","item",item,"uom",uom,"quantity",quantity)));
    }

    @Test
    void acceptsScopedOutboundDemandAndKeepsConversionAndDestinationSnapshots() throws Exception {
        var f = outbound();
        var body = demand("code","MANUAL-1","PRODUCT","CS","1.25");
        var created = json(call("POST",f.root+"/orders",body,null,"manual"),200);
        String id = created.getString("id");
        assertThat(created.getString("status")).isEqualTo("DRAFT");
        assertThat(json(call("POST",f.root+"/orders",body,null,"manual"),200).getString("id")).isEqualTo(id);
        var lines = json(call("GET",f.root+"/lines?parent="+id,null,null,null),200).getJSONArray("items");
        assertThat(lines.length()).isEqualTo(1);
        assertThat(lines.getJSONObject(0).getString("requested_quantity")).isEqualTo("1.25");
        assertThat(lines.getJSONObject(0).getString("ordered_quantity")).isEqualTo("15");
        assertThat(lines.getJSONObject(0).getString("allocated_quantity")).isEqualTo("0");
        assertThat(json(call("GET",f.root+"/address-snapshots?parent="+id,null,null,null),200)
                .getJSONArray("items").getJSONObject(0).getString("line1")).isEqualTo("11 Market Street");
        assertThat(call("POST",f.root+"/orders",demand("code","BAD-ITEM","UNKNOWN","CS","1"),null,"invalid-item").statusCode()).isEqualTo(400);
        assertThat(call("POST",f.root+"/orders",demand("code","BAD-UOM","PRODUCT","BX","1"),null,"invalid-uom").statusCode()).isEqualTo(400);
        var badDates = header("NORMAL");
        badDates.put("lateShipDate","2020-01-01");
        assertThat(call("POST",f.root+"/orders",Map.of("code","BAD-DATES","header",badDates,"lines",body.get("lines")),
                null,"invalid-date").statusCode()).isEqualTo(400);
        assertThat(json(call("POST",f.root+"/orders/"+id+"/validate",null,"\"0\"",null),200).getString("status")).isEqualTo("OPEN");
        assertThat(call("POST",f.root+"/orders/"+id+"/validate",null,"\"0\"",null).statusCode()).isEqualTo(412);
        assertThat(as(System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN"),"GET",f.root+"/orders/"+id,null,null,null).statusCode()).isEqualTo(403);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory.inventory_balance WHERE tenant_id=? AND warehouse_id=?",
                Long.class,f.fixture.tenant(),f.fixture.warehouse())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory.reservation WHERE tenant_id=? AND warehouse_id=?",
                Long.class,f.fixture.tenant(),f.fixture.warehouse())).isZero();
        assertThat(jdbc.queryForList("SELECT event_type FROM event.outbox_event WHERE tenant_id=? AND warehouse_id=? ORDER BY id",
                String.class,f.fixture.tenant(),f.fixture.warehouse())).containsExactly("outbound.order.created","outbound.order.validated");
    }

    @Test
    void importsOutboundJsonAndCsvWithDurableRowResultsAndSafeReplays() throws Exception {
        var f = outbound();
        String single = f.root+"/orders/external/RMS";
        var existing = demand("externalReference","RMS-1","PRODUCT","EA","5");
        String id = json(call("POST",single,existing,null,"external"),200).getString("id");
        var replay = json(call("POST",single,existing,null,"external-new-key"),200);
        assertThat(replay.getString("id")).isEqualTo(id);
        assertThat(replay.getBoolean("duplicate")).isTrue();
        assertThat(call("POST",single,demand("externalReference","RMS-1","PRODUCT","EA","6"),null,"different").statusCode()).isEqualTo(409);
        var request = Map.of("controlReference","BATCH-1","orders",List.of(existing,
                demand("externalReference","RMS-1","PRODUCT","EA","7"),demand("externalReference","RMS-2","LATER","EA","1"),
                demand("externalReference","RMS-3","PRODUCT","EA","1")));
        var batch = json(call("POST",f.root+"/imports/RMS/json",request,null,"batch"),200);
        assertThat(batch.getLong("duplicate_count")).isEqualTo(1);
        assertThat(batch.getLong("failed_count")).isEqualTo(2);
        assertThat(batch.getLong("imported_count")).isEqualTo(1);
        String batchId = batch.getString("id");
        assertThat(json(call("POST",f.root+"/imports/RMS/json",request,null,"batch"),200).getString("id")).isEqualTo(batchId);
        var errors = json(call("GET",f.root+"/import-errors?parent="+batchId,null,null,null),200);
        assertThat(errors.toString()).contains("CONFLICTING_EXTERNAL_ORDER","ORDER_VALIDATION_FAILED");
        var record = json(call("GET",f.root+"/import-records?q=RMS-2",null,null,null),200).getJSONArray("items").getJSONObject(0);
        String master = "/api/v1/master/tenants/"+f.fixture.tenant();
        long item = master(master+"/items",Map.of("code","LATER","name","New assignment","baseUom","EA",
                "lotControlled",false,"serialControlled",false,"expirationRequired",false,
                "hazmat",false,"temperatureControlled",false,"conveyable",true));
        master(master+"/items/"+item+"/warehouses/"+f.fixture.warehouse()+"/assignments",
                Map.of("pickMode","EACH","replenishmentEnabled",false));
        var retried = json(call("POST",f.root+"/import-records/"+record.getString("id")+"/retry",null,"\"1\"",null),200);
        assertThat(retried.getString("status")).isEqualTo("IMPORTED");
        assertThat(retried.getLong("attempt")).isEqualTo(2);
        var day = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        String columns = "external_reference,order_type,priority,service_level,customer,store,supplier,destination_warehouse_id,"
                + "destination,route,event_code,requested_ship_date,late_ship_date,delivery_date,delivery_instructions,"
                + "line_reference,item,uom,quantity,lot,min_shelf_life_days";
        String row = String.join(",",List.of("ERP-1","CUSTOMER","HIGH","STANDARD","BUYER","","","","SHIP","","",
                day.toString(),day.plusDays(1).toString(),"","\"Deliver, ring bell\"","1","PRODUCT","CS","2","","0"));
        var imported = json(csv(f.root+"/imports/ERP/csv?controlReference=ERP-BATCH",columns+"\r\n"+row+"\r\n","csv-order"),200);
        assertThat(imported.getLong("imported_count")).isEqualTo(1);
        var order = json(call("GET",f.root+"/orders?priority=HIGH&destination=SHIP&q=ERP-1",null,null,null),200)
                .getJSONArray("items").getJSONObject(0);
        assertThat(order.getString("delivery_instructions")).isEqualTo("Deliver, ring bell");
        assertThat(json(call("GET",f.root+"/lines?parent="+order.getString("id"),null,null,null),200)
                .getJSONArray("items").getJSONObject(0).getString("ordered_quantity")).isEqualTo("24");
    }

    Stored storeStock(String quantity) throws Exception {
        var fixture = fixture();
        policy(fixture, false);
        long receiving = location(fixture, "RECEIVE", "RECEIVING", null);
        long storage = location(fixture, "STORAGE", "STORAGE", "500");
        var product = product(fixture, false, false);
        long po = createOrder(fixture, product, quantity);
        String receipt = openReceipt(fixture, po, null, receiving, "INVENTORY");
        long line = first(fixture, "purchase-order-lines").getLong("id");
        var scan = scan(line, quantity, "EA", false);
        scan.put("lpnCode", "INVENTORY-1");
        long balance = json(call("POST", receipt + "/scan", scan, null, "stock"), 200).getLong("balance_id");
        long task = json(call("POST", fixture.path + "/putaway-requests", Map.of("balanceId", balance),
                null, null), 200).getLong("task_id");
        json(call("POST", fixture.path + "/putaway-tasks/" + task + "/start", null, "\"0\"", null), 200);
        json(call("POST", fixture.path + "/putaway-tasks/" + task + "/confirm",
                Map.of("lpn", "INVENTORY-1", "destination", "STORAGE"), "\"1\"", null), 200);
        return new Stored(fixture, product, balance, storage);
    }

    @Test
    void controlsOutboundLifecycleSplitsAndBackordersWithoutChangingStock() throws Exception {
        var f = outbound();
        long holdCode = reason(f.fixture(),"HOLD","OUT-HOLD");
        long cancel = reason(f.fixture(),"CANCELLATION","OUT-CANCEL");
        long change = reason(f.fixture(),"OTHER","OUT-SPLIT");
        String id = json(call("POST",f.root+"/orders",demand("code","LIFECYCLE","PRODUCT","EA","12"),null,"create"),200).getString("id");
        String order = f.root+"/orders/"+id;
        json(call("POST",order+"/validate",null,"\"0\"",null),200);
        var hold = json(call("POST",order+"/hold",Map.of("reasonCodeId",holdCode,"notes","Customer review"),"\"1\"",null),200);
        var cancellation = Map.of("reasonCodeId",cancel,"notes","Cancelled by customer");
        assertThat(call("POST",order+"/cancel",cancellation,"\"2\"","while-held").statusCode()).isEqualTo(409);
        json(call("POST",f.root+"/holds/"+hold.getString("id")+"/release",Map.of("notes","Customer verified"),"\"0\"",null),200);
        try (var tasks = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first = tasks.submit(() -> call("PUT",order,header("HIGH"),"\"3\"",null).statusCode());
            var second = tasks.submit(() -> call("PUT",order,header("LOW"),"\"3\"",null).statusCode());
            assertThat(List.of(first.get(),second.get())).containsExactlyInAnyOrder(200,412);
        }
        String line = json(call("GET",f.root+"/lines?parent="+id,null,null,null),200).getJSONArray("items").getJSONObject(0).getString("id");
        var splitInput = Map.of("childCode","LIFECYCLE-CHILD","reasonCodeId",change,"notes","Validate partial shipment later",
                "lines",List.of(Map.of("lineId",line,"quantity","4")));
        var split = json(call("POST",order+"/split",splitInput,"\"4\"","split"),200);
        String child = split.getString("child_order_id");
        assertThat(json(call("POST",order+"/split",splitInput,"\"4\"","split"),200).getString("child_order_id")).isEqualTo(child);
        assertThat(json(call("GET",f.root+"/lines?parent="+child,null,null,null),200).getJSONArray("items").getJSONObject(0)
                .getString("ordered_quantity")).isEqualTo("4");
        assertThat(json(call("GET",f.root+"/lines/"+line,null,null,null),200).getString("remaining_quantity")).isEqualTo("8");
        var deferred = json(call("POST",order+"/backorder",Map.of("reasonCodeId",change,"notes","Await supplier confirmation",
                "lineId",line,"quantity","3","reviewDate",java.time.LocalDate.now().plusDays(1).toString()),"\"5\"",null),200);
        assertThat(deferred.getString("status")).isEqualTo("OPEN");
        json(call("POST",f.root+"/backorders/"+deferred.getString("id")+"/reopen",Map.of("notes","Reviewed"),"\"0\"",null),200);
        json(call("POST",order+"/cancel",Map.of("reasonCodeId",cancel,"notes","Cancelled two base units","lineId",line,"quantity","2"),
                "\"7\"","partial"),200);
        assertThat(json(call("GET",f.root+"/lines/"+line,null,null,null),200).getString("remaining_quantity")).isEqualTo("6");
        var finalRecord = json(call("POST",order+"/cancel",cancellation,"\"8\"","remainder"),200);
        assertThat(finalRecord.getString("status")).isEqualTo("CANCELLED");
        var fulfillment = json(call("GET",f.root+"/lines/"+line,null,null,null),200);
        assertThat(fulfillment.getString("cancelled_quantity")).isEqualTo("8");
        assertThat(fulfillment.getString("split_quantity")).isEqualTo("4");
        assertThat(fulfillment.getString("shipped_quantity")).isEqualTo("0");
        assertThat(json(call("GET",f.root+"/history?parent="+id,null,null,null),200).toString()).contains("BACKORDER","RELEASE_HOLD","CANCEL");
        assertThat(jdbc.queryForList("SELECT event_type FROM event.outbox_event WHERE tenant_id=? AND warehouse_id=?",
                String.class,f.fixture().tenant(),f.fixture().warehouse())).contains("outbound.order.held","outbound.order.hold.released",
                        "outbound.order.backordered","outbound.order.split","outbound.order.cancelled","outbound.order.updated");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory.reservation WHERE tenant_id=? AND warehouse_id=?",
                Long.class,f.fixture().tenant(),f.fixture().warehouse())).isZero();
    }

    @Test
    void evaluatesWarehouseLocalOutboundEligibilityAgainstRealStockWithoutReservations() throws Exception {
        var stocked = storeStock("4");
        var f = buyer(stocked.fixture,stocked.product);
        String root = f.root();
        var zones = List.of(java.time.ZoneId.of("Pacific/Kiritimati"),java.time.ZoneId.of("Pacific/Honolulu"));
        var utc = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        var localZone = zones.stream().filter(zone -> !java.time.LocalDate.now(zone).equals(utc)).findFirst().orElse(zones.getFirst());
        var localDay = java.time.LocalDate.now(localZone);
        var policy = new java.util.LinkedHashMap<String,Object>(Map.ofEntries(
                Map.entry("timeZone",localZone.toString()),Map.entry("planningDays",0),Map.entry("requireRoute",false),
                Map.entry("maxPriorityRank",4),Map.entry("lateShipAction","WARN"),Map.entry("allowPartial",false),
                Map.entry("shortageAction","BLOCK"),Map.entry("allowSplit",true),Map.entry("allowBackorder",true),
                Map.entry("ageWarningDays",5),Map.entry("eventCodes",List.of("WINTER"))));
        json(call("PUT",root+"/policy",policy,"\"0\"",null),200);
        var options = header("HIGH");
        options.put("requestedShipDate",localDay.toString());
        options.put("lateShipDate",localDay.plusDays(1).toString());
        options.put("eventCode","WINTER");
        var lines = List.of(Map.of("lineReference","A","item","PRODUCT","uom","EA","quantity","6"));
        String id = json(call("POST",root+"/orders",Map.of("code","PLAN","header",options,"lines",lines),
                null,"plan"),200).getString("id");
        json(call("POST",root+"/orders/"+id+"/validate",null,"\"0\"",null),200);
        var strict = evaluation(root,id);
        assertThat(strict.getString("planning_date")).isEqualTo(localDay.toString());
        assertThat(strict.getBoolean("eligible")).isFalse();
        assertThat(strict.toString()).contains("INVENTORY_SHORTAGE","PARTIAL_FULFILLMENT_DISABLED");
        assertThat(strict.getJSONArray("lines").getJSONObject(0).getString("coverable_quantity")).isEqualTo("4");
        policy.put("allowPartial",true);
        policy.put("shortageAction","PARTIAL");
        json(call("PUT",root+"/policy",policy,"\"1\"",null),200);
        assertThat(json(call("GET",root+"/orders/"+id,null,null,null),200).getString("eligibility")).isEqualTo("UNEVALUATED");
        var partial = evaluation(root,id);
        assertThat(partial.getBoolean("eligible")).isTrue();
        assertThat(partial.getLong("policy_revision")).isEqualTo(2);
        assertThat(partial.toString()).contains("PARTIAL_COVERAGE");
        assertThat(json(call("GET",root+"/wave-eligible-orders?sort=priority&eventCode=WINTER",null,null,null),200)
                .getLong("totalElements")).isEqualTo(1);
        assertThat(json(call("POST",root+"/selection-summary",Map.of("orderIds",List.of(id)),null,null),200)
                .getJSONArray("quantities").getJSONObject(0).getString("remaining_quantity")).isEqualTo("6");
        assertThat(evaluation(root,id).getBoolean("eligible")).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM event.outbox_event WHERE tenant_id=? AND warehouse_id=? AND event_type='outbound.order.eligibility.changed'
                """,Long.class,f.fixture().tenant(),f.fixture().warehouse())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT quantity FROM inventory.inventory_balance WHERE id=?",java.math.BigDecimal.class,
                stocked.balance)).isEqualByComparingTo("4");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory.reservation WHERE tenant_id=? AND warehouse_id=?",
                Long.class,f.fixture().tenant(),f.fixture().warehouse())).isZero();
    }

    JSONObject evaluation(String root,String id) throws Exception {
        var response = call("POST",root+"/eligibility",Map.of("orderIds",List.of(id)),null,null);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return new org.json.JSONArray(response.body()).getJSONObject(0);
    }

    @Test
    void findsScopedOutboundDiagnosticsAndLinksMissingEventsToHistory() throws Exception {
        var f = outbound();
        String root = f.root();
        var requested = java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(60);
        var options = header("NORMAL");
        options.put("requestedShipDate",requested.toString());
        options.put("lateShipDate",requested.plusDays(1).toString());
        var lines = List.of(Map.of("lineReference","A","item","PRODUCT","uom","CS","quantity","1"));
        long id = json(call("POST",root+"/orders",Map.of("code","EVIDENCE","header",options,"lines",lines),
                null,"evidence"),200).getLong("id");
        String order = root+"/orders/"+id;
        var validated = json(call("POST",order+"/validate",null,"\"0\"",null),200);
        var original = demand("externalReference","RMS-EVIDENCE","PRODUCT","EA","1");
        json(call("POST",root+"/orders/external/RMS",original,null,"intake"),200);
        json(call("POST",root+"/imports/RMS/json",Map.of("controlReference","DIAGNOSTIC","orders",List.of(original,
                demand("externalReference","RMS-EVIDENCE","PRODUCT","EA","2"))),null,"import"),200);
        long reason = reason(f.fixture(),"HOLD","OUT-EVIDENCE");
        json(call("POST",order+"/hold",Map.of("reasonCodeId",reason,"notes","Customer review"),"\"1\"",null),200);
        json(call("PUT",root+"/policy",Map.ofEntries(Map.entry("timeZone","UTC"),Map.entry("planningDays",7),
                Map.entry("requireRoute",true),Map.entry("maxPriorityRank",4),Map.entry("lateShipAction","BLOCK"),
                Map.entry("allowPartial",false),Map.entry("shortageAction","BLOCK"),Map.entry("allowSplit",true),
                Map.entry("allowBackorder",true),Map.entry("ageWarningDays",1)), "\"0\"",null),200);
        try (var owner = DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"),
                System.getenv("WAREHOUSE_MIGRATION_USER"),System.getenv("WAREHOUSE_MIGRATION_PASSWORD"))) {
            assertThat(owner.getCatalog()).isEqualTo("warehouse_os_test");
            fault(owner,"UPDATE outbound.outbound_order SET created_at=clock_timestamp()-interval '3 days' WHERE tenant_id=? AND id=?",
                    f.fixture().tenant(),id);
            fault(owner,"DELETE FROM outbound.order_fulfillment WHERE tenant_id=? AND order_id=?",f.fixture().tenant(),id);
            fault(owner,"UPDATE master.item_warehouse SET status='INACTIVE' WHERE tenant_id=? AND item_id=?",
                    f.fixture().tenant(),f.product().item());
            fault(owner,"UPDATE master.item_uom SET status='INACTIVE' WHERE tenant_id=? AND item_id=?",
                    f.fixture().tenant(),f.product().item());
            fault(owner,"DELETE FROM event.outbox_event WHERE tenant_id=? AND aggregate_id=? AND event_type='outbound.order.validated'",
                    f.fixture().tenant(),id);
        }
        var findings = json(call("GET",root+"/diagnostics?size=100",null,null,null),200);
        assertThat(findings.toString()).contains("ORDER_MISSING_FROM_PLANNER","INVALID_ITEM_CONFIGURATION","INVALID_UOM_CONVERSION",
                "MISSING_ROUTE","ACTIVE_ORDER_HOLD","AGED_OPEN_ORDER","FAILED_IMPORT","DUPLICATE_EXTERNAL_ORDER",
                "OUTSIDE_PLANNING_WINDOW","INCONSISTENT_FULFILLMENT","MISSING_OUTBOX_EVENT");
        var missing = json(call("GET",root+"/diagnostics?status=MISSING_OUTBOX_EVENT&parent="+id,null,null,null),200)
                .getJSONArray("items").getJSONObject(0);
        assertThat(missing.getString("detail")).isEqualTo("outbound.order.validated");
        assertThat(missing.getLong("policy_revision")).isEqualTo(1);
        assertThat(missing.getString("correlation_id")).isNotBlank();
        assertThat(validated.getString("status")).isEqualTo("OPEN");
        var other = outbound();
        assertThat(json(call("GET",other.root()+"/diagnostics",null,null,null),200).getLong("totalElements")).isZero();
        assertThat(call("GET",other.root()+"/orders/"+id,null,null,null).statusCode()).isEqualTo(404);
        assertThat(as(System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN"),"GET",root+"/diagnostics",null,null,null).statusCode()).isEqualTo(403);
    }

    @Test
    void rollsBackLineHistoryWhenOutboundValidationLosesItsRequiredRoute() throws Exception {
        var f = outbound();
        String order = json(call("POST",f.root()+"/orders",demand("code","ROLLBACK","PRODUCT","EA","7"),null,"rollback"),200)
                .getString("id");
        json(call("PUT",f.root()+"/policy",Map.ofEntries(Map.entry("timeZone","UTC"),Map.entry("planningDays",7),
                Map.entry("requireRoute",true),Map.entry("maxPriorityRank",4),Map.entry("lateShipAction","BLOCK"),
                Map.entry("allowPartial",false),Map.entry("shortageAction","BLOCK"),Map.entry("allowSplit",true),
                Map.entry("allowBackorder",true),Map.entry("ageWarningDays",1)),"\"0\"",null),200);
        assertThat(call("POST",f.root()+"/orders/"+order+"/validate",null,"\"0\"",null).statusCode()).isEqualTo(400);
        var line = json(call("GET",f.root()+"/lines?parent="+order,null,null,null),200).getJSONArray("items").getJSONObject(0);
        assertThat(line.getString("status")).isEqualTo("DRAFT");
        assertThat(line.getString("version")).isEqualTo("0");
        assertThat(json(call("GET",f.root()+"/history?parent="+order,null,null,null),200).toString()).doesNotContain("VALIDATE");
        assertThat(jdbc.queryForList("SELECT event_type FROM event.outbox_event WHERE tenant_id=? AND warehouse_id=?",
                String.class,f.fixture().tenant(),f.fixture().warehouse())).containsExactly("outbound.order.created");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit.audit_event WHERE tenant_id=? AND warehouse_id=? AND action='VALIDATE'",
                Long.class,f.fixture().tenant(),f.fixture().warehouse())).isZero();
    }

    @Test
    void forecastsOnlyLotsWithTheRequiredWarehouseShelfLife() throws Exception {
        var fixture = fixture();
        var receivingPolicy = new java.util.LinkedHashMap<String,Object>(policyInput(false));
        receivingPolicy.put("allowLotMix",true);
        json(call("PUT",fixture.path()+"/policy",receivingPolicy,"\"0\"",null),200);
        long receiving = location(fixture,"RECEIVE","RECEIVING",null);
        location(fixture,"STORAGE","STORAGE","500");
        var product = product(fixture,true,false);
        var f = buyer(fixture,product);
        long po = createOrder(fixture,product,"5");
        String receipt = openReceipt(fixture,po,null,receiving,"DATED");
        long lineId = first(fixture,"purchase-order-lines").getLong("id");
        var today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        for (String lot : List.of("NEAR","FAR")) {
            var input = scan(lineId,"NEAR".equals(lot)?"2":"3","EA",false);
            input.put("lot",lot);
            input.put("lpnCode","LPN-"+lot);
            input.put("expiry",today.plusDays("NEAR".equals(lot)?5:30).toString());
            String balance = json(call("POST",receipt+"/scan",input,null,lot),200).getString("balance_id");
            String task = json(call("POST",fixture.path()+"/putaway-requests",Map.of("balanceId",balance),null,null),200).getString("task_id");
            String path = fixture.path()+"/putaway-tasks/"+task;
            json(call("POST",path+"/start",null,"\"0\"",null),200);
            json(call("POST",path+"/confirm",Map.of("lpn","LPN-"+lot,"destination","STORAGE"),"\"1\"",null),200);
        }
        var ids = new ArrayList<String>();
        for (String order : List.of("FLEXIBLE","FIXED-LOT")) {
            var line = new java.util.LinkedHashMap<>(Map.of("lineReference","1","item","PRODUCT","uom","EA","quantity","4",
                    "minShelfLifeDays","10"));
            if ("FIXED-LOT".equals(order)) line.put("lot","NEAR");
            var saved = json(call("POST",f.root()+"/orders",Map.of("code",order,"header",header("NORMAL"),"lines",List.of(line)),
                    null,order),200);
            ids.add(saved.getString("id"));
            json(call("POST",f.root()+"/orders/"+saved.getString("id")+"/validate",null,"\"0\"",null),200);
        }
        var response = call("POST",f.root()+"/eligibility",Map.of("orderIds",ids),null,null);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        var results = new org.json.JSONArray(response.body());
        assertThat(results.getJSONObject(0).getJSONArray("lines").getJSONObject(0).getString("coverable_quantity")).isEqualTo("3");
        assertThat(results.getJSONObject(1).getJSONArray("lines").getJSONObject(0).getString("coverable_quantity")).isEqualTo("0");
        assertThat(results.getJSONObject(1).toString()).contains("LOT_OR_SHELF_LIFE_SHORTAGE");
    }

    @Test
    void appliesDestinationAndPartnerRulesToEveryOutboundOrderType() throws Exception {
        var f = outbound();
        long company = jdbc.queryForObject("SELECT company_id FROM facility.warehouse_master WHERE id=?",
                Long.class,f.fixture().warehouse());
        long destinationWarehouse = catalog("/api/v1/companies/"+company+"/warehouses","TRANSFER-DEST");
        long buyer = json(call("GET",f.root()+"/customers?q=BUYER",null,null,null),200).getJSONArray("items").getJSONObject(0).getLong("id");
        long address = json(call("GET",f.root()+"/destinations?q=SHIP",null,null,null),200).getJSONArray("items").getJSONObject(0).getLong("id");
        master("/api/v1/master/tenants/"+f.fixture().tenant()+"/stores",
                Map.of("code","STORE","name","Retail store","customerId",buyer,"addressId",address));
        var demand = List.of(Map.of("lineReference","1","item","PRODUCT","uom","EA","quantity","2"));
        for (String type : List.of("STORE_REPLENISHMENT","ECOMMERCE","CUSTOMER","WHOLESALE","TRANSFER","VENDOR_RETURN","SPECIAL")) {
            var header = header("NORMAL");
            header.put("type",type);
            switch (type) {
                case "STORE_REPLENISHMENT" -> {
                    header.remove("customer");
                    header.put("store","STORE");
                }
                case "TRANSFER" -> {
                    header.remove("customer");
                    header.remove("destination");
                    header.put("destinationWarehouseId",destinationWarehouse);
                }
                case "VENDOR_RETURN" -> {
                    header.remove("customer");
                    header.put("supplier","SUPPLY");
                }
                case "SPECIAL" -> header.remove("customer");
                default -> { }
            }
            var created = json(call("POST",f.root()+"/orders",Map.of("code","DEMAND-"+type,"header",header,"lines",demand),
                    null,"type-"+type),200);
            assertThat(created.getString("order_type")).isEqualTo(type);
        }
        assertThat(json(call("GET",f.root()+"/orders",null,null,null),200).getLong("totalElements")).isEqualTo(7);
        assertThat(json(call("GET",f.root()+"/dashboard",null,null,null),200).getJSONArray("items").getJSONObject(0)
                .getLong("order_count")).isEqualTo(7);
    }

    void fault(Connection owner,String sql,long tenant,long id) throws Exception {
        try (var update = owner.prepareStatement(sql)) {
            update.setLong(1,tenant);
            update.setLong(2,id);
            assertThat(update.executeUpdate()).isEqualTo(1);
        }
    }

    @Test
    void serializesInventoryReservationsAndConsumesOnce() throws Exception {
        var stored = storeStock("3");
        String root = inventory(stored.fixture);
        var demand = Map.of("itemId", stored.product.item, "source", "INTERNAL", "reference", "REQ-1", "quantity", "3");
        long one = json(call("POST", root + "/demands", demand, null, null), 200).getLong("id");
        long two = json(call("POST", root + "/demands", Map.of("itemId", stored.product.item, "source", "INTERNAL",
                "reference", "REQ-2", "quantity", "3"), null, null), 200).getLong("id");
        String expiry = java.time.OffsetDateTime.now().plusHours(4).toString();
        Map<String, Object> left = Map.of("balanceId", stored.balance, "demandId", one, "quantity", "2", "expiresAt", expiry, "allowPartial", false);
        Map<String, Object> right = Map.of("balanceId", stored.balance, "demandId", two, "quantity", "2", "expiresAt", expiry, "allowPartial", false);
        long reserved;
        try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var a = threads.submit(() -> call("POST", root + "/reservations", left, null, "first"));
            var b = threads.submit(() -> call("POST", root + "/reservations", right, null, "second"));
            var resultA = a.get();
            var resultB = b.get();
            assertThat(List.of(resultA.statusCode(), resultB.statusCode())).containsExactlyInAnyOrder(200, 409);
            reserved = json(resultA.statusCode() == 200 ? resultA : resultB, 200).getLong("id");
        }
        var first = json(call("GET", root + "/details/" + stored.balance, null, null, null), 200);
        assertThat(first.getString("allocatable_quantity")).isEqualTo("1");
        String action = root + "/reservations/" + reserved + "/consume";
        var request = Map.of("quantity", "1");
        json(call("POST", action, request, "\"0\"", "consume"), 200);
        json(call("POST", action, request, "\"0\"", "consume"), 200);
        var after = json(call("GET", root + "/details/" + stored.balance, null, null, null), 200);
        assertThat(after.getString("quantity")).isEqualTo("2");
        assertThat(after.getString("reserved_quantity")).isEqualTo("1");
        jdbc.update("UPDATE inventory.reservation SET expires_at=clock_timestamp()-interval '1 second' WHERE id=?", reserved);
        assertThat(json(call("GET", root + "/details/" + stored.balance, null, null, null), 200)
                .getString("allocatable_quantity")).isEqualTo("2");
        assertThat(json(call("POST", root + "/reservations/" + reserved + "/expire", null, "\"1\"", null), 200)
                .getString("status")).isEqualTo("EXPIRED");
    }

    @Test
    void approvesCorrectionsIndependentlyAndProtectsLiveCommitments() throws Exception {
        var stored = storeStock("5");
        String root = inventory(stored.fixture);
        inventoryPolicy(root, "2");
        long adjustment = reason(stored.fixture, "ADJUSTMENT", "ADJ");
        long reason = reason(stored.fixture, "HOLD", "HOLD");
        var positive = adjustment(adjustment, stored.balance, "2");
        JSONObject requested = json(call("POST", root + "/adjustments", positive, null, "plus"), 200);
        assertThat(requested.getString("status")).isEqualTo("APPROVED");
        String execute = root + "/adjustments/" + requested.getString("id") + "/execute";
        json(call("POST", execute, null, "\"0\"", "execute-plus"), 200);
        json(call("POST", execute, null, "\"0\"", "execute-plus"), 200);
        assertThat(call("POST", execute, null, "\"0\"", "different-key").statusCode()).isEqualTo(412);
        var minus = json(call("POST", root + "/adjustments", adjustment(adjustment, stored.balance, "-3"), null, "minus"), 200);
        String job = root + "/adjustments/" + minus.getString("id");
        assertThat(minus.getString("status")).isEqualTo("PENDING");
        String drafts = policyDrafts(stored.fixture, "INVENTORY");
        assertThat(call("POST", drafts, inventoryPolicyInput("4", 90, 30), "\"1\"", null).statusCode()).isEqualTo(400);
        var draft = json(call("POST", drafts, inventoryPolicyInput("4", 30, 90), "\"1\"", null), 201);
        String proposal = drafts + "/" + draft.getString("id");
        json(call("POST", proposal + "/validate", null, "\"0\"", null), 200);
        assertThat(json(call("GET", root + "/policy", null, null, null), 200).getLong("revision")).isEqualTo(1);
        assertThat(json(call("POST", proposal + "/activate", null, "\"1\"", null), 200)
                .getLong("installed_revision")).isEqualTo(2);
        assertThat(json(call("GET", root + "/policy", null, null, null), 200).getLong("adjustment_threshold")).isEqualTo(4);
        assertThat(json(call("GET", job, null, null, null), 200).getString("status")).isEqualTo("PENDING");
        assertThat(call("POST", job + "/approve", null, "\"0\"", null).statusCode()).isEqualTo(409);
        String viewer = System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN");
        assertThat(viewer).isNotBlank();
        String grant = grantApprover(stored.fixture, viewer);
        try {
            assertThat(as(viewer, "POST", job + "/execute", null, "\"0\"", "denied").statusCode()).isEqualTo(403);
            json(as(viewer, "POST", job + "/approve", null, "\"0\"", null), 200);
            json(call("POST", job + "/execute", null, "\"1\"", "execute-minus"), 200);
        } finally {
            assertThat(call("DELETE", grant, null, null, null).statusCode()).isEqualTo(204);
        }
        long demand = json(call("POST", root + "/demands", Map.of("itemId", stored.product.item, "source", "INTERNAL",
                "reference", "HOLD-CHECK", "quantity", "3"), null, null), 200).getLong("id");
        json(call("POST", root + "/reservations", Map.of("balanceId", stored.balance, "demandId", demand,
                "quantity", "3", "allowPartial", false, "expiresAt", java.time.OffsetDateTime.now().plusHours(4).toString()),
                null, "commit"), 200);
        var hold = new java.util.HashMap<String, Object>(Map.of("balanceId", stored.balance, "reasonCodeId", reason,
                "quantity", "2", "justification", "Inspect a picked unit"));
        assertThat(call("POST", root + "/holds", hold, null, "conflict").statusCode()).isEqualTo(409);
        hold.put("quantity", "1");
        var applied = json(call("POST", root + "/holds", hold, null, "hold"), 200);
        var position = json(call("GET", root + "/details/" + stored.balance, null, null, null), 200);
        assertThat(position.getString("held_quantity")).isEqualTo("1");
        assertThat(position.getString("reserved_quantity")).isEqualTo("3");
        assertThat(position.getString("allocatable_quantity")).isEqualTo("0");
        json(call("POST", root + "/holds/" + applied.getJSONArray("hold_ids").getString(0) + "/release", null, "\"0\"", null), 200);
        assertThat(json(call("GET", root + "/details/" + stored.balance, null, null, null), 200)
                .getString("allocatable_quantity")).isEqualTo("1");
        assertThat(jdbc.queryForObject("""
                SELECT sum(stock_delta) FROM inventory.inventory_transaction WHERE tenant_id=? AND warehouse_id=? AND balance_id=?
                """, java.math.BigDecimal.class, stored.fixture.tenant, stored.fixture.warehouse, stored.balance)).isEqualByComparingTo("4");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM event.outbox_event WHERE tenant_id=? AND warehouse_id=? AND event_type='inventory.adjusted'
                """, Long.class, stored.fixture.tenant, stored.fixture.warehouse)).isEqualTo(2);
    }

    @Test
    void movesWholeAndSplitLpnsWithoutChangingWarehouseQuantity() throws Exception {
        var stored = storeStock("5");
        String root = inventory(stored.fixture);
        long splitSlot = location(stored.fixture, "SPLIT", "STORAGE", "2");
        long fullSlot = location(stored.fixture, "FULL", "STORAGE", "10");
        assertThat(call("POST", root + "/movements", Map.of("balanceId", stored.balance,
                "quantity", "3", "splitLpnCode", "PART", "destinationLocationId", splitSlot), null, "too-large").statusCode())
                .isEqualTo(409);
        var request = Map.of("balanceId", stored.balance, "quantity", "2", "splitLpnCode", "PART", "destinationLocationId", splitSlot);
        var plan = json(call("POST", root + "/movements", request, null, "split"), 200);
        assertThat(json(call("POST", root + "/movements", request, null, "split"), 200).getString("id")).isEqualTo(plan.getString("id"));
        var reserved = json(call("GET", root + "/details/" + stored.balance, null, null, null), 200);
        assertThat(reserved.getString("allocatable_quantity")).isEqualTo("0");
        assertThat(call("POST", root + "/movements", request, null, "competing").statusCode()).isEqualTo(409);
        String move = root + "/movements/" + plan.getString("id");
        json(call("POST", move + "/start", null, "\"0\"", null), 200);
        assertThat(call("POST", move + "/confirm", Map.of("lpn", "INVENTORY-1", "destination", "FULL"),
                "\"1\"", null).statusCode()).isEqualTo(400);
        json(call("POST", move + "/confirm", Map.of("lpn", "INVENTORY-1", "destination", "SPLIT"),
                "\"1\"", null), 200);
        var after = json(call("GET", root + "/details/" + stored.balance, null, null, null), 200);
        assertThat(after.getString("quantity")).isEqualTo("3");
        var whole = json(call("POST", root + "/movements", Map.of("lpnId", after.getString("lpn_id"),
                "destinationLocationId", fullSlot), null, "whole"), 200);
        String next = root + "/movements/" + whole.getString("id");
        json(call("POST", next + "/start", null, "\"0\"", null), 200);
        json(call("POST", next + "/confirm", Map.of("lpn", "INVENTORY-1", "destination", "FULL"), "\"1\"", null), 200);
        assertThat(jdbc.queryForObject("SELECT sum(quantity) FROM inventory.inventory_balance WHERE tenant_id=? AND warehouse_id=?",
                java.math.BigDecimal.class, stored.fixture.tenant, stored.fixture.warehouse)).isEqualByComparingTo("5");
        assertThat(jdbc.queryForObject("""
                SELECT sum(stock_delta) FROM inventory.inventory_transaction WHERE tenant_id=? AND warehouse_id=? AND action LIKE 'SPLIT%'
                """, java.math.BigDecimal.class, stored.fixture.tenant, stored.fixture.warehouse)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM event.outbox_event WHERE tenant_id=? AND warehouse_id=? AND event_type='inventory.moved'
                """, Long.class, stored.fixture.tenant, stored.fixture.warehouse)).isEqualTo(2);
    }

    @Test
    void locksCountLocationsAndResolvesBlindVariancesThroughApprovedAdjustments() throws Exception {
        var stored = storeStock("5");
        String root = inventory(stored.fixture);
        long spare = location(stored.fixture, "SPARE", "STORAGE", "500");
        long reason = reason(stored.fixture, "ADJUSTMENT", "COUNT");
        String plan = json(call("POST", root + "/count-plans",
                Map.of("code", "CYCLE-1", "kind", "CYCLE", "itemId", stored.product.item,
                        "locationIds", List.of(stored.storage)), null, null), 200).getString("id");
        json(call("POST", root + "/count-plans/" + plan + "/open", null, "\"0\"", null), 200);
        var task = json(call("GET", root + "/count-tasks", null, null, null), 200).getJSONArray("items").getJSONObject(0);
        assertThat(task.has("expected_quantity")).isFalse();
        assertThat(json(call("GET", root + "/details/" + stored.balance, null, null, null), 200)
                .getString("allocatable_quantity")).isEqualTo("0");
        assertThat(call("POST", root + "/movements", Map.of("balanceId", stored.balance, "destinationLocationId", spare),
                null, "locked").statusCode()).isEqualTo(409);
        String counts = root + "/count-tasks/" + task.getString("id");
        var scan = Map.of("location", "STORAGE", "lpn", "INVENTORY-1", "quantity", "4");
        json(call("POST", counts + "/start", null, "\"0\"", null), 200);
        var result = json(call("POST", counts + "/submit", scan, "\"1\"", "first-count"), 200);
        assertThat(result.getString("status")).isEqualTo("VARIANCE");
        var replay = json(call("POST", counts + "/submit", scan, "\"1\"", "first-count"), 200);
        assertThat(replay.getString("id")).isEqualTo(result.getString("id"));
        assertThat(replay.getString("version")).isEqualTo(result.getString("version"));
        String variants = root + "/count-variances";
        String variance = json(call("GET", variants, null, null, null), 200).getJSONArray("items").getJSONObject(0).getString("id");
        var approval = Map.of("reasonCodeId", reason, "notes", "Independent count verified the shortage");
        assertThat(call("POST", variants + "/" + variance + "/approve", approval, "\"0\"", null).statusCode()).isEqualTo(409);
        assertThat(call("POST", root + "/count-plans/" + plan + "/complete", null, "\"1\"", null).statusCode()).isEqualTo(409);
        String viewer = System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN");
        String grant = grantApprover(stored.fixture, viewer);
        try {
            json(as(viewer, "POST", variants + "/" + variance + "/recount", null, "\"0\"", null), 200);
            json(call("POST", counts + "/start", null, "\"3\"", null), 200);
            json(call("POST", counts + "/submit", scan, "\"4\"", "recount"), 200);
            var open = json(call("GET", variants + "?status=OPEN", null, null, null), 200).getJSONArray("items").getJSONObject(0);
            json(as(viewer, "POST", variants + "/" + open.getString("id") + "/approve", approval, "\"0\"", null), 200);
        } finally {
            assertThat(call("DELETE", grant, null, null, null).statusCode()).isEqualTo(204);
        }
        json(call("POST", root + "/count-plans/" + plan + "/complete", null, "\"1\"", null), 200);
        var detail = json(call("GET", root + "/details/" + stored.balance, null, null, null), 200);
        assertThat(detail.getString("quantity")).isEqualTo("4");
        assertThat(detail.getString("allocatable_quantity")).isEqualTo("4");
        String physical = json(call("POST", root + "/count-plans", Map.of("code", "PHYSICAL-1", "kind", "PHYSICAL",
                "locationIds", List.of(spare)), null, null), 200).getString("id");
        json(call("POST", root + "/count-plans/" + physical + "/open", null, "\"0\"", null), 200);
        String empty = json(call("GET", root + "/count-tasks?status=OPEN", null, null, null), 200)
                .getJSONArray("items").getJSONObject(0).getString("id");
        json(call("POST", root + "/count-tasks/" + empty + "/start", null, "\"0\"", null), 200);
        json(call("POST", root + "/count-tasks/" + empty + "/submit", Map.of("location", "SPARE", "quantity", "0"),
                "\"1\"", "empty"), 200);
        json(call("POST", root + "/count-plans/" + physical + "/complete", null, "\"1\"", null), 200);
        assertThat(json(call("GET", root + "/physical-sessions", null, null, null), 200)
                .getJSONArray("items").getJSONObject(0).getString("status")).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM event.outbox_event WHERE tenant_id=? AND warehouse_id=? AND event_type='inventory.count.completed'
                """, Long.class, stored.fixture.tenant, stored.fixture.warehouse)).isEqualTo(2);
    }

    Map<String, Object> adjustment(long reason, long balance, String delta) {
        return Map.of("reasonCodeId", reason, "justification", "Verified unit correction",
                "lines", List.of(Map.of("balanceId", balance, "delta", delta)));
    }

    @Test
    void reconcilesExternalEvidenceWithoutChangingPhysicalStock() throws Exception {
        var stored = storeStock("12");
        String root = inventory(stored.fixture);
        var snapshot = json(call("POST", root + "/snapshots", Map.of("controlReference", "WMS-CLOSE"),
                null, "capture"), 200);
        String id = snapshot.getString("id");
        String at = snapshot.getString("captured_at");
        String csv = root + "/reconciliations/csv?localSnapshotId=" + id + "&source=RMS&controlReference=CONTROL&observedAt=" + at;
        var session = json(csv(csv, "item,uom,quantity\r\n\"PRODUCT\",CS,0.5\r\n", "csv"), 200);
        assertThat(session.getString("status")).isEqualTo("REVIEW");
        assertThat(csv(csv, "item,uom,quantity\nPRODUCT,CS,0.5", "different").statusCode()).isEqualTo(409);
        String issuesPath = root + "/reconciliation-details?parent=" + session.getString("id");
        var issue = json(call("GET", issuesPath + "&status=QUANTITY_DIFFERENCE", null, null, null), 200)
                .getJSONArray("items").getJSONObject(0);
        assertThat(issue.getString("external_quantity")).isEqualTo("6");
        assertThat(issue.getString("wms_quantity")).isEqualTo("12");
        String incident=supportScenario(stored.fixture(), "INVENTORY", "RECONCILIATION", session.getLong("id"), "QUANTITY_DIFFERENCE");
        assertThat(json(call("GET", issuesPath + "&status=PENDING_CONFIRMATION", null, null, null), 200)
                .getLong("totalElements")).isEqualTo(1);
        var atEarlier = java.time.OffsetDateTime.parse(at).minusHours(2).toInstant().toString();
        var earlier = json(call("POST", root + "/reconciliations", Map.of("source", "RMS", "controlReference", "OLDER",
                "observedAt", atEarlier, "localSnapshotId", id,
                "lines", List.of(Map.of("item", "PRODUCT", "uom", "EA", "quantity", "0"))), null, "older"), 200);
        var evidence = json(call("GET", root + "/reconciliation-evidence?parent=" + earlier.getString("id"), null, null, null), 200)
                .getJSONArray("items").getJSONObject(0);
        assertThat(evidence.getString("stock_delta")).isEqualTo("12");
        var invalid = json(call("POST", root + "/reconciliations", Map.of("source", "RMS", "controlReference", "BAD",
                "observedAt", at, "localSnapshotId", id, "lines", List.of(
                        Map.of("item", "PRODUCT", "uom", "EA", "quantity", "12"),
                        Map.of("item", "PRODUCT", "uom", "CS", "quantity", "1"),
                        Map.of("item", "MISSING", "uom", "EA", "quantity", "1"))), null, "bad"), 200);
        assertThat(json(call("GET", root + "/reconciliation-details?parent=" + invalid.getString("id"), null, null, null), 200)
                .toString()).contains("DUPLICATE_EXTERNAL", "INVALID_MAPPING");
        assertThat(call("POST", root + "/reconciliations/" + session.getString("id") + "/resolve",
                Map.of("note", "External reporting delay"), "\"9\"", null).statusCode()).isEqualTo(412);
        json(call("POST", root + "/reconciliations/" + session.getString("id") + "/resolve",
                Map.of("note", "External reporting delay"), "\"0\"", null), 200);
        verifySupport(incident);
        assertThat(json(call("GET", root + "/details/" + stored.balance, null, null, null), 200)
                .getString("quantity")).isEqualTo("12");
    }

    @Test
    void alertsForNearAndExpiredLotsAndRemovesExpiredAllocation() throws Exception {
        var fixture = fixture();
        policy(fixture, false);
        long receiving = location(fixture, "RECEIVE", "RECEIVING", null);
        location(fixture, "STORAGE", "STORAGE", "500");
        var product = product(fixture, true, false);
        String receipt = openReceipt(fixture, createOrder(fixture, product, "2"), null, receiving, "EXPIRY");
        var scan = scan(first(fixture, "purchase-order-lines").getLong("id"), "2", "EA", false);
        scan.put("lpnCode", "DATED");
        scan.put("lot", "LOT-1");
        scan.put("expiry", java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(2).toString());
        var balance = json(call("POST", receipt + "/scan", scan, null, "dated"), 200).getString("balance_id");
        long task = json(call("POST", fixture.path + "/putaway-requests", Map.of("balanceId", balance), null, null), 200)
                .getLong("task_id");
        json(call("POST", fixture.path + "/putaway-tasks/" + task + "/start", null, "\"0\"", null), 200);
        json(call("POST", fixture.path + "/putaway-tasks/" + task + "/confirm",
                Map.of("lpn", "DATED", "destination", "STORAGE"), "\"1\"", null), 200);
        String root = inventory(fixture);
        var expiring = json(call("GET", root + "/expiry-alerts/" + balance, null, null, null), 200);
        assertThat(expiring.getString("expiry_status")).isEqualTo("NEAR_EXPIRY");
        try (var owner = DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"),
                System.getenv("WAREHOUSE_MIGRATION_USER"), System.getenv("WAREHOUSE_MIGRATION_PASSWORD"));
                var age = owner.prepareStatement("""
                        UPDATE inventory.inventory_lot SET expiration_date=(now() AT TIME ZONE 'UTC')::date-1
                        WHERE tenant_id=? AND warehouse_id=? AND id=?
                        """)) {
            assertThat(owner.getCatalog()).isEqualTo("warehouse_os_test");
            age.setLong(1, fixture.tenant);
            age.setLong(2, fixture.warehouse);
            age.setLong(3, expiring.getLong("lot_id"));
            assertThat(age.executeUpdate()).isEqualTo(1);
        }
        var expired = json(call("GET", root + "/expiry-alerts/" + balance, null, null, null), 200);
        assertThat(expired.getString("expiry_status")).isEqualTo("EXPIRED");
        assertThat(expired.getString("allocatable_quantity")).isEqualTo("0");
        assertThat(json(call("GET", root + "/aging/" + balance, null, null, null), 200)
                .getString("age_bucket")).isEqualTo("RECENT");
    }

    HttpResponse<String> csv(String path, String body, String key) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + token).header("Content-Type", "text/csv; charset=UTF-8")
                .header("Idempotency-Key", key).POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void exposesScopedInventoryFindingsAndDetectsLedgerAndConfirmationFaults() throws Exception {
        var stored = storeStock("5");
        String root = inventory(stored.fixture);
        long reason = reason(stored.fixture, "ADJUSTMENT", "DIAGNOSTIC");
        inventoryPolicy(root, "10");
        var adjustment = json(call("POST", root + "/adjustments", adjustment(reason, stored.balance, "1"),
                null, "diagnostic-request"), 200);
        String id = adjustment.getString("id");
        json(call("POST", root + "/adjustments/" + id + "/execute", null, "\"0\"", "diagnostic-execute"), 200);
        assertThat(json(call("GET", root + "/diagnostics", null, null, null), 200).getLong("totalElements")).isZero();
        try (var owner = DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"),
                System.getenv("WAREHOUSE_MIGRATION_USER"), System.getenv("WAREHOUSE_MIGRATION_PASSWORD"));
                var damage = owner.prepareStatement("""
                        UPDATE inventory.inventory_balance SET quantity=quantity+1
                        WHERE tenant_id=? AND warehouse_id=? AND id=?
                        """);
                var missing = owner.prepareStatement("""
                        DELETE FROM event.outbox_event WHERE tenant_id=? AND warehouse_id=?
                         AND aggregate_id=? AND event_type='inventory.adjusted'
                        """)) {
            assertThat(owner.getCatalog()).isEqualTo("warehouse_os_test");
            damage.setLong(1,stored.fixture.tenant);
            damage.setLong(2,stored.fixture.warehouse);
            damage.setLong(3,stored.balance);
            assertThat(damage.executeUpdate()).isEqualTo(1);
            missing.setLong(1,stored.fixture.tenant);
            missing.setLong(2,stored.fixture.warehouse);
            missing.setLong(3,Long.parseLong(id));
            assertThat(missing.executeUpdate()).isEqualTo(1);
        }
        var findings = json(call("GET", root + "/diagnostics", null, null, null), 200);
        assertThat(findings.toString()).contains("LEDGER_BALANCE_MISMATCH","MISSING_CONFIRMATION_EVENT");
        var broken = json(call("GET", root + "/diagnostics?status=MISSING_CONFIRMATION_EVENT", null, null, null), 200)
                .getJSONArray("items").getJSONObject(0);
        assertThat(broken.getString("reason_code_id")).isEqualTo(Long.toString(reason));
        assertThat(broken.isNull("correlation_id")).isFalse();
        var audit = json(call("GET", "/api/v1/audit/events?warehouseId=" + stored.fixture.warehouse
                + "&correlationId=" + broken.getString("correlation_id"), null, null, null), 200);
        assertThat(audit.toString()).contains("inventory_adjustment", "EXECUTE");
        var other = fixture();
        assertThat(json(call("GET", inventory(other) + "/diagnostics", null, null, null), 200)
                .getLong("totalElements")).isZero();
        String viewer = System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN");
        assertThat(as(viewer, "GET", root + "/diagnostics", null, null, null).statusCode()).isEqualTo(403);
        assertThat(as(viewer, "POST", root + "/adjustments", adjustment(reason, stored.balance, "1"), null, "denied")
                .statusCode()).isEqualTo(403);
    }

    long reason(Fixture fixture, String type, String code) throws Exception {
        return master("/api/v1/master/tenants/" + fixture.tenant + "/reason-codes",
                Map.of("code", code, "name", type, "transactionType", type, "requiresComment", true));
    }

    void inventoryPolicy(String root, String threshold) throws Exception {
        json(call("PUT", root + "/policy", inventoryPolicyInput(threshold, 30, 90), "\"0\"", null), 200);
    }

    private Map<String, Object> inventoryPolicyInput(String threshold, int young, int old) {
        return Map.of("adjustmentThreshold", threshold, "restrictExpired", true, "nearExpiryDays", 10,
                "ageYoungDays", young, "ageOldDays", old, "reconciliationWindowMinutes", 60);
    }

    private String policyDrafts(Fixture fixture, String family) {
        return "/api/v1/administration/tenants/" + fixture.tenant + "/warehouses/" + fixture.warehouse
                + "/policies/" + family + "/drafts";
    }

    String grantApprover(Fixture fixture, String viewer) throws Exception {
        String principal = new String(java.util.Base64.getUrlDecoder().decode(viewer.split("\\.")[1]),
                java.nio.charset.StandardCharsets.UTF_8);
        String subject = new JSONObject(principal).getString("sub");
        var users = json(call("GET", "/api/v1/iam/users?size=100", null, null, null), 200).getJSONArray("items");
        String user = null;
        for (int index = 0; index < users.length(); index++) {
            var row = users.getJSONObject(index);
            if (subject.equals(row.getString("subject"))) user = row.getString("id");
        }
        if (user == null) user = json(call("POST", "/api/v1/iam/users", Map.of("subject", subject, "displayName", "Inventory approver"),
                null, null), 201).getString("id");
        String code = "APPROVER_" + UUID.randomUUID().toString().substring(0,8).toUpperCase(Locale.ROOT);
        long role = json(call("POST", "/api/v1/iam/roles", Map.of("code", code, "name", "Inventory approver",
                "scope", "TENANT", "permissions", List.of("inventory.approve")), null, null), 201).getLong("id");
        fixtureRoles.add(role);
        String grants = "/api/v1/iam/users/" + user + "/grants";
        return grants + "/" + json(call("POST", grants, Map.of("roleId", role, "tenantId", fixture.tenant), null, null),
                201).getString("id");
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

    static String inventory(Fixture fixture) {
        return "/api/v1/inventory/tenants/" + fixture.tenant + "/warehouses/" + fixture.warehouse;
    }

    HttpResponse<String> call(String method, String path, Map<String, ?> payload, String match, String key) throws Exception {
        return as(token, method, path, payload, match, key);
    }

    HttpResponse<String> as(String accessToken, String method, String path, Map<String, ?> payload, String match, String key) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + accessToken);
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
            for (String grant : recoveryGrants) {
                assertThat(call("DELETE",grant,null,null,null).statusCode()).isIn(204,404);
            }
            try (var owner = DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"),
                    System.getenv("WAREHOUSE_MIGRATION_USER"), System.getenv("WAREHOUSE_MIGRATION_PASSWORD"))) {
                assertThat(owner.getCatalog()).isEqualTo("warehouse_os_test");
                owner.setAutoCommit(false);
                for (long tenant : tenants) purge(owner, tenant);
                try (var delete=owner.prepareStatement("DELETE FROM iam.role_master WHERE id=?")) {
                    for (long role:fixtureRoles) { delete.setLong(1,role);delete.executeUpdate(); }
                }
                owner.commit();
            }
            for (String record : catalog.reversed()) {
                assertThat(call("DELETE", record, null, null, null).statusCode()).isIn(204, 404);
            }
        } finally {
            http.close();
        }
    }

    private String supportScenario(Fixture fixture, String category, String entity, long reference, String wanted) throws Exception {
        if (System.getenv("WAREHOUSE_COPILOT_ENGINE_PORT") == null) return null;
        String base="/api/v1/support/tenants/"+fixture.tenant()+"/warehouses/"+fixture.warehouse()+"/incidents";
        var incident=json(call("POST",base,Map.of("category",category,"severity","HIGH","title","Investigate "+category,
                "description","Synthetic operational incident", "origin","MANUAL", "affectedType",entity,"affectedId",reference),null,null),201);
        String path=base+"/"+incident.getString("id");
        var plan=json(call("POST",path+"/investigations",null,"\"0\"",null),201);
        String selectedModel = "AUTOMATION".equals(category) ? System.getenv("WAREHOUSE_TEST_AUTOMATION_GEMINI_MODEL")
                : List.of("WAVE","INVENTORY","LOADING","SHIPPING").contains(category) ? System.getenv("WAREHOUSE_TEST_SUPPORT_GEMINI_MODEL") : null;
        boolean model=selectedModel!=null;
        if (model) requestSupportModel(fixture);
        var evidence=runSupport(path+"/investigations/"+plan.getString("id"),model);
        assertThat(evidence.toString()).as("actual %s evidence",category).contains(wanted);
        if (model) {
            var hypotheses=evidence.getJSONArray("assessments");
            var interpretations=new java.util.ArrayList<JSONObject>();
            for (int index=0;index<hypotheses.length();index++) {
                var item=hypotheses.getJSONObject(index);
                if ("MODEL".equals(item.getString("basis"))) interpretations.add(item);
            }
            assertThat(interpretations).isNotEmpty();
            assertThat(interpretations.getFirst().getString("provider")).isEqualTo(selectedModel);
            if ("AUTOMATION".equals(category)) {
                for (var interpretation : interpretations) {
                    assertThat(interpretation.getString("conclusion")).isIn("POSSIBLE","PROBABLE","UNKNOWN","REJECTED");
                }
            }
            System.out.printf("Support live Gemini %s %s model=%s assessed evidence in %d ms%n",category,wanted,selectedModel,
                    interpretations.getFirst().getInt("model_latency_ms"));
        }
        return path;
    }

    private void shipmentDeliveryIncident(Fixture fixture, long shipment) throws Exception {
        String integration="/api/v1/integration/tenants/"+fixture.tenant()+"/warehouses/"+fixture.warehouse();
        long external=json(call("POST",integration+"/systems",Map.of("code","SUPPORT-TRANSPORT","name","Synthetic failed receiver"),null,null),200).getLong("id");
        long endpoint=json(call("POST",integration+"/endpoints",Map.of("code","FIXTURE","systemId",external,
                "destinationRef","SUPPORT_FIXTURE"),null,null),200).getLong("id");
        long definition=json(call("PUT",integration+"/interfaces",Map.ofEntries(Map.entry("code","SUPPORT-OUTBOX"),Map.entry("systemId",external),
                Map.entry("direction","OUTBOUND"),Map.entry("transactionType","BUSINESS_EVENT"),Map.entry("transport","HTTP"),Map.entry("schemaVersion",1),
                Map.entry("endpointId",endpoint),Map.entry("acknowledgement","EVENT_ID"),Map.entry("timeoutSeconds",3),Map.entry("maxAttempts",2),
                Map.entry("initialRetrySeconds",1)),"\"0\"",null),200).getLong("id");
        long subscription=json(call("POST",integration+"/subscriptions",Map.of("interfaceId",definition,"eventType","shipment.confirmed","afterEventId",0),null,null),200).getLong("id");
        long delivery=jdbc.queryForObject("""
                INSERT INTO event.outbox_delivery(tenant_id,warehouse_id,subscription_id,event_id,status,attempt_count,last_error_code)
                SELECT tenant_id,warehouse_id,?,id,'DEAD_LETTER',1,'ACK_MISSING' FROM event.outbox_event
                WHERE tenant_id=? AND warehouse_id=? AND event_type='shipment.confirmed' AND aggregate_type='shipment' AND aggregate_id=?
                RETURNING id
                """,Long.class,subscription,fixture.tenant(),fixture.warehouse(),shipment);
        jdbc.update("""
                INSERT INTO event.delivery_attempt(tenant_id,warehouse_id,delivery_id,attempt_number,status,finished_at,error_code,correlation_id)
                VALUES (?,?,?,1,'FAILED',clock_timestamp(),'ACK_MISSING',?)
                """,fixture.tenant(),fixture.warehouse(),delivery,UUID.randomUUID());
        String incident=supportScenario(fixture,"SHIPPING","SHIPMENT",shipment,"DELIVERY_RECORDED_FAILURE");
        assertThat(jdbc.queryForObject("SELECT status FROM event.outbox_delivery WHERE id=?",String.class,delivery)).isEqualTo("DEAD_LETTER");
        String path=recoveryPlan(fixture,incident,"REPLAY_SHIPMENT_DELIVERY");
        long company=jdbc.queryForObject("SELECT company_id FROM facility.warehouse_master WHERE id=?",Long.class,fixture.warehouse());
        long stockChanges=jdbc.queryForObject("SELECT count(*) FROM inventory.inventory_transaction WHERE tenant_id=? AND action='SHIP'",Long.class,fixture.tenant());
        var command=Map.of("revision",1,"sequence",1,"confirmed",true);
        var receipt=json(call("POST",path+"/execute",command,null,null),200);
        assertThat(receipt.getJSONObject("after").getString("status")).isEqualTo("QUEUED");
        assertThat(com.warehouseos.operations.RecoveryDeliveryFixture.deliver(context,fixture.tenant(),company,fixture.warehouse())).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM event.outbox_delivery d JOIN event.delivery_attempt a ON d.id=a.delivery_id
                JOIN event.delivery_acknowledgement ack ON ack.attempt_id=a.id
                WHERE d.id=? AND d.status='ACKNOWLEDGED' AND ack.external_event_id=d.event_id::text AND a.attempt_number=2
                """,Long.class,delivery)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory.inventory_transaction WHERE tenant_id=? AND action='SHIP'",Long.class,fixture.tenant())).isEqualTo(stockChanges);
        assertThat(json(call("POST",path+"/execute",command,null,null),200).getString("attemptId")).isEqualTo(receipt.getString("attemptId"));
    }

    private String recoveryPlan(Fixture fixture,String incident,String action) throws Exception {
        long id=Long.parseLong(incident.substring(incident.lastIndexOf('/')+1));
        long run=jdbc.queryForObject("SELECT max(id) FROM support.investigation WHERE incident_id=?",Long.class,id);
        String base="/api/v1/recovery/tenants/"+fixture.tenant()+"/warehouses/"+fixture.warehouse();
        var response=call("GET",base+"/candidates?incident="+id+"&investigation="+run,null,null,null);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        var candidates=new org.json.JSONArray(response.body());
        assertThat(candidates.length()).as(response.body()).isEqualTo(1);
        var candidate=candidates.getJSONObject(0);
        assertThat(candidate.getString("action")).isEqualTo(action);
        var draft=new java.util.LinkedHashMap<String,Object>(Map.of("reason","Operate on the approved evidence-backed target",
                "steps",List.of(Map.of("action",action,"evidenceId",candidate.getLong("evidenceId")))));
        if (System.getenv("WAREHOUSE_TEST_RECOVERY_GEMINI_MODEL")!=null) {
            requestSupportModel(fixture);
            var suggestion=json(call("POST",base+"/suggestions",Map.of("incidentId",id,"investigationId",run),null,null),200);
            assertThat(suggestion.getString("status")).as(suggestion.toString()).isEqualTo("SUGGESTED");
            assertThat(suggestion.getJSONObject("candidate").getString("evidenceId")).isEqualTo(candidate.getString("evidenceId"));
            System.out.printf("Live recovery %s model=%s latency_ms=%d%n",action,suggestion.getString("model"),suggestion.getInt("latencyMs"));
            draft.put("suggestionId",suggestion.getLong("id"));
        }
        var created=json(call("POST",base+"/requests",Map.of("incidentId",id,"investigationId",run,"draft",draft),null,null),201);
        String path=base+"/requests/"+created.getString("id");
        json(call("POST",path+"/decision",Map.of("decision","SUBMIT","reason","Ready for signed review"),"\"0\"",null),200);
        var review=Map.of("decision","APPROVE","reason","Evidence and approved target checked");
        if ("REPLAN_WAVE".equals(action)) {
            json(call("POST",path+"/decision",review,"\"1\"",null),200);
        } else {
            String reviewer=System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN");
            String subject=new JSONObject(new String(java.util.Base64.getUrlDecoder().decode(reviewer.split("\\.")[1]),java.nio.charset.StandardCharsets.UTF_8)).getString("sub");
            var users=jdbc.queryForList("SELECT id FROM iam.user_profile WHERE subject=?",Long.class,subject);
            long person=users.isEmpty()?json(call("POST","/api/v1/iam/users",Map.of("subject",subject,"displayName","Recovery reviewer"),null,null),201).getLong("id"):users.getFirst();
            long role=json(call("POST","/api/v1/iam/roles",Map.of("code","SHIP_RECOVERY_"+fixture.warehouse(),"name","Shipment recovery reviewer",
                    "scope","WAREHOUSE","permissions",List.of("recovery.read","recovery.approve","support.read","support.evidence",
                            "integration.read","integration.replay","integration.dead_letter","shipping.read")),null,null),201).getLong("id");
            fixtureRoles.add(role);
            String grant="/api/v1/iam/users/"+person+"/grants";
            long grantId=json(call("POST",grant,Map.of("roleId",role,"tenantId",fixture.tenant(),"warehouseId",fixture.warehouse()),null,null),201).getLong("id");
            recoveryGrants.add(grant+"/"+grantId);
            json(as(reviewer,"POST",path+"/decision",review,"\"1\"",null),200);
        }
        return path;
    }

    private void requestSupportModel(Fixture fixture) throws Exception {
        String endpoint="/api/v1/copilot/tenants/"+fixture.tenant()+"/warehouses/"+fixture.warehouse()+"/model";
        var current=json(call("GET",endpoint,null,null,null),200);
        if (!current.optBoolean("allow_external_classification")) {
            json(call("PUT",endpoint,Map.of("provider","GEMINI","allowExternalClassification",true),"\"0\"",null),200);
        }
    }

    private static String prediction(Fixture fixture) {
        return "/api/v1/prediction/tenants/"+fixture.tenant()+"/warehouses/"+fixture.warehouse();
    }

    private void verifyPredictiveWork(Fixture fixture,long item,long wave) throws Exception {
        String root=prediction(fixture);
        var stock=json(call("POST",root+"/inventory",Map.of("itemId",item,"days",7,"scenarioDemand",11,"agingDays",90),null,null),200)
                .getJSONObject("evidence");
        assertThat(stock.getJSONObject("features").getDouble("physical")).isEqualTo(8.0);
        assertThat(stock.getJSONObject("features").getDouble("available")).isEqualTo(3.0);
        assertThat(stock.getJSONObject("result").getDouble("shortage")).isEqualTo(8.0);
        var estimate=json(call("POST",root+"/waves/"+wave,Map.of("workers",1,"unitsPerHour",60,"tasksPerHour",30),null,null),200)
                .getJSONObject("evidence").getJSONObject("result");
        assertThat(estimate.getDouble("minutes")).isEqualTo(5.0);
        if (System.getenv("WAREHOUSE_TEST_PREDICTION_FALLBACK")!=null) {
            assertThat(estimate.getString("kind")).isEqualTo("DETERMINISTIC_FALLBACK");
            return;
        }
        assertThat(estimate.getString("kind")).isEqualTo("DETERMINISTIC");
        var me=json(call("GET","/api/v1/me",null,null,null),200).getLong("id");
        var proposal=json(call("POST",root+"/scenarios",Map.of("waveId",wave,"unitsPerHour",60,
                "pickers",List.of(Map.of("id",me,"minutes",60,"zones",List.of(fixture.zone())))),null,null),200);
        assertThat(proposal.getString("status")).as(proposal.toString()).isEqualTo("FEASIBLE");
        assertThat(proposal.getJSONObject("result").getJSONArray("recommendations").length()).isEqualTo(1);
        var constrained=json(call("POST",root+"/scenarios",Map.of("waveId",wave,"unitsPerHour",60,
                "pickers",List.of(Map.of("id",me,"minutes",1,"zones",List.of(fixture.zone())))),null,null),200);
        assertThat(constrained.getString("status")).isEqualTo("INFEASIBLE");
        assertThat(constrained.getJSONObject("result").getJSONArray("recommendations").length()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM task.work_task WHERE tenant_id=? AND task_type='PICK' AND assigned_actor_id IS NOT NULL",
                Long.class,fixture.tenant())).isZero();
    }

    private org.json.JSONObject runSupport(String path, boolean model) throws Exception {
        return runSupport(path, model, model);
    }

    private org.json.JSONObject runSupport(String path, boolean model, boolean mayRetry) throws Exception {
        var plan=json(call("GET",path,null,null,null),200);
        for (int round=0; round<8 && "READY".equals(plan.getString("status")); round++) {
            plan=json(call("POST",path+"/advance",Map.of("sequence",plan.getInt("active_step"),"useModel",model),null,null),200);
        }
        assertThat(plan.toString()).contains("REPORT_READY");
        var failure = java.util.regex.Pattern.compile("PROVIDER_(?:TIMEOUT|INVALID_OUTPUT|UNAVAILABLE|RATE_LIMIT)|ENGINE_(?:TIMEOUT|UNAVAILABLE)").matcher(plan.toString());
        if (mayRetry && "PARTIAL".equals(plan.getString("status")) && failure.find()) {
            System.out.printf("Support live Gemini acceptance retried a reviewed plan after %s%n",failure.group());
            String incident=path.substring(0,path.lastIndexOf("/investigations/"));
            String revision=json(call("GET",incident,null,null,null),200).getString("version");
            var retry=json(call("POST",incident+"/investigations",null,"\""+revision+"\"",null),201);
            return runSupport(incident+"/investigations/"+retry.getString("id"),true,false);
        }
        assertThat(plan.getString("status")).as("persisted plan %s",plan).isEqualTo("COMPLETE");
        return json(call("GET",path+"/evidence",null,null,null),200);
    }

    private void verifySupport(String incident) throws Exception {
        if (incident==null) return;
        json(call("POST",incident+"/status",Map.of("action","RECORD_MANUAL_RESOLUTION","note","Existing workflow completed by operator"),"\"1\"",null),200);
        var plan=json(call("POST",incident+"/investigations?verify=true",null,"\"2\"",null),201);
        assertThat(runSupport(incident+"/investigations/"+plan.getString("id"),false).getJSONObject("report").getString("verification"))
                .isEqualTo("RESOLVED");
    }

    private void purge(Connection owner, long tenant) throws Exception {
        try (var clear = owner.prepareStatement("UPDATE wave.wave_header SET active_plan_id=NULL WHERE tenant_id=?")) {
            clear.setLong(1,tenant);
            clear.executeUpdate();
        }
        for (String table : new String[] {"automation.exception","automation.pick_application","automation.acknowledgement",
                "automation.device_event","automation.command_attempt","automation.command_history","automation.command",
                "automation.connection_session","automation.routing_rule","automation.device_address","automation.station",
                "automation.adapter_configuration","automation.controller",
                "prediction.incident_evidence","prediction.feedback","prediction.serving_observation","prediction.optimization_result",
                "prediction.optimization_scenario","prediction.forecast","prediction.prediction","prediction.model_state",
                "prediction.model_candidate","prediction.evaluation_result","prediction.training_run","prediction.feature_snapshot","prediction.dataset",
                "recovery.verification","recovery.receipt","recovery.attempt","recovery.approval","recovery.history",
                "recovery.plan_step","recovery.plan","recovery.suggestion","recovery.request","recovery.policy",
                "support.feedback","support.assessment_evidence","support.assessment","support.evidence",
                "support.investigation_report","support.investigation_step","support.investigation","support.timeline","support.incident",
                "support.article","workbench.query_history","workbench.validation","workbench.scope_lease","ai.model_configuration",
                "monitoring.operational_log","integration.replay_history","event.delivery_acknowledgement","event.delivery_attempt","event.delivery_checkpoint","event.outbox_delivery","event.delivery_subscription",
                "integration.interface_definition","integration.endpoint","integration.external_system","event.operation_key", "event.outbox_event",
                "transport.dispatch", "transport.document", "shipping.confirmation_failure",
                "shipping.confirmation_line", "shipping.confirmation", "shipping.exception",
                "loading.reopening", "loading.closure", "yard.trailer_seal",
                "loading.verification_finding", "loading.verification", "loading.scan",
                "loading.assignment", "loading.load_shipment", "loading.load_header",
                "shipping.tracking_history", "shipping.shipment_history", "shipping.shipment_line",
                "shipping.shipment_carton", "shipping.shipment", "shipping.policy",
                "yard.visit_history", "yard.gate_transaction",
                "packing.staging_confirmation", "packing.staging_assignment",
                "packing.label_generation", "packing.label_request",
                "packing.exception", "packing.carton_history", "packing.reversal", "packing.carton_content", "packing.carton",
                "packing.cartonization_candidate", "packing.cartonization_line", "packing.cartonization_plan", "packing.carton_type",
                "packing.item_rule", "packing.station_session", "picking.short_pick_resolution", "picking.short_pick",
                "picking.reversal", "picking.confirmation", "picking.container",
                "task.execution_location", "replenishment.confirmation", "replenishment.request",
                "task.work_group_member", "task.work_group",
                "task.execution_dependency", "task.execution_exception", "wave.release_attempt", "wave.release_backorder", "wave.pick_detail",
                "wave.allocation_result", "wave.order_commitment", "wave.wave_release", "wave.replenishment_requirement", "wave.shortage",
                "wave.allocation_candidate", "wave.allocation_request", "wave.plan_detail", "wave.wave_plan", "wave.wave_demand",
                "wave.wave_order", "wave.wave_exception", "wave.wave_history", "wave.wave_header", "wave.wave_selection_rule",
                "wave.wave_template", "wave.allocation_rule", "wave.allocation_strategy", "wave.release_policy", "wave.pick_location",
                "outbound.order_import_error",
                "outbound.order_import_record", "outbound.order_import_batch", "outbound.order_eligibility_result",
                "outbound.order_release_request", "outbound.order_cancellation", "outbound.order_backorder", "outbound.order_split",
                "outbound.order_exception", "outbound.order_hold", "outbound.order_status_history", "outbound.order_route",
                "outbound.order_address", "outbound.order_fulfillment", "outbound.outbound_order_line", "outbound.outbound_order",
                "inventory.reconciliation_evidence",
                "inventory.reconciliation_detail", "inventory.external_snapshot_line", "inventory.reconciliation_session",
                "inventory.snapshot_line", "inventory.stock_snapshot", "inventory.count_variance",
                "inventory.count_result", "inventory.count_task", "inventory.count_location", "inventory.physical_session",
                "inventory.count_plan", "inventory.movement_history",
                "inventory.movement_serial", "inventory.movement_line", "inventory.movement_request", "inventory.transfer_request", "inventory.hold_history",
                "inventory.adjustment_serial", "inventory.adjustment_line", "inventory.adjustment", "inventory.reservation_history",
                "inventory.reservation", "inventory.demand_reference", "inventory.inventory_policy", "putaway.putaway_confirmation",
                "putaway.putaway_exception", "putaway.putaway_candidate", "putaway.putaway_assignment", "task.task_status_history",
                "task.work_task", "putaway.putaway_request", "putaway.putaway_rule", "putaway.putaway_strategy", "quality.inspection_result",
                "quality.inspection_request", "inbound.receipt_exception",
                "inbound.receipt_status_history", "inbound.receipt_confirmation", "inbound.receipt_line",
                "inbound.receipt_lpn", "inbound.receipt", "inbound.inbound_shipment",
                "inbound.dock_appointment", "yard.trailer_visit", "yard.gate", "yard.trailer", "inbound.asn_line", "inbound.asn_carton",
                "inbound.asn_pallet", "inbound.asn", "inbound.purchase_order_schedule", "inbound.purchase_order_line",
                "inbound.purchase_order", "inventory.inventory_transaction",
                "inventory.inventory_hold", "inventory.inventory_serial", "inventory.inventory_balance", "inventory.lpn_detail",
                "inventory.inventory_lot", "inventory.inventory_lpn", "config.receiving_policy", "config.location_profile",
                "config.policy_draft", "config.outbound_policy", "config.operating_warehouse", "master.item_warehouse", "master.item_barcode", "master.item_packaging",
                "master.item_uom", "master.item_dimension",
                "master.item_master", "master.supplier_master", "master.route_master", "master.store_master",
                "master.customer_master", "master.carrier_master", "master.address_master", "master.reason_code"}) {
            try (var delete = owner.prepareStatement("DELETE FROM " + table + " WHERE tenant_id = ?")) {
                delete.setLong(1, tenant);
                delete.executeUpdate();
            }
        }
    }
}
