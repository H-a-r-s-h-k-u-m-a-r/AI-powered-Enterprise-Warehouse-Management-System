package com.warehouseos;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.Base64;
import java.util.UUID;

import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "WAREHOUSE_TEST_POSTGRES", matches = "true")
@EnabledIfEnvironmentVariable(named = "WAREHOUSE_TEST_ADMIN_TOKEN", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
class EnterpriseFoundationTest {

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.require(registry);
    }

    private static final String API = "/api/v1";
    private static final String TENANTS = API + "/tenants";

    @Autowired
    private JdbcTemplate jdbc;

    @LocalServerPort
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final ArrayList<String> created = new ArrayList<>();
    private final ArrayList<Long> masterTenants = new ArrayList<>();
    private final String prefix = "TEST_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
    private final String adminToken = System.getenv("WAREHOUSE_TEST_ADMIN_TOKEN");

    @BeforeEach
    void requireDedicatedDatabase() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class))
                .as("Use local-postgres.ps1 -TestDatabase for tests that write records")
                .isEqualTo("warehouse_os_test");
    }

    @AfterEach
    void removeCreatedRecords() throws Exception {
        try {
            for (long tenant : masterTenants) removeMasterFixtures(tenant);
            for (String path : created.reversed()) {
                assertThat(call("DELETE", path, null).statusCode()).isIn(204, 404);
            }
        } finally {
            client.close();
        }
    }

    private void removeMasterFixtures(long tenant) throws Exception {
        try (var owner = DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"),
                System.getenv("WAREHOUSE_MIGRATION_USER"), System.getenv("WAREHOUSE_MIGRATION_PASSWORD"))) {
            owner.setAutoCommit(false);
            for (String table : new String[] {"reason_code", "route_master", "store_master", "carrier_master", "customer_master",
                    "supplier_master", "address_master", "item_storage_rule", "item_warehouse", "item_barcode", "item_dimension",
                    "item_packaging", "item_uom",
                    "item_master", "item_category"}) {
                try (var delete = owner.prepareStatement("DELETE FROM master." + table + " WHERE tenant_id = ?")) {
                    delete.setLong(1, tenant);
                    delete.executeUpdate();
                }
            }
            owner.commit();
        }
    }

    @Test
    void maintainsItemAndCategoryWithRealAuthorizationAndAudit() throws Exception {
        String tenant = id(create(TENANTS, prefix, "Master data test tenant"));
        String other = id(create(TENANTS, prefix + "_OTHER", "Other tenant"));
        masterTenants.add(Long.valueOf(tenant));
        String root = API + "/master/tenants/" + tenant;
        var category = json(call("POST", root + "/categories", masterWrite(
                Map.of("code", "FOOD", "name", "Food"))), 201);
        String categoryPath = root + "/categories/" + category.getString("id");
        var item = new java.util.HashMap<String, Object>(Map.ofEntries(
                Map.entry("code", "sku-1"), Map.entry("name", "Sample item"), Map.entry("baseUom", "EA"),
                Map.entry("lotControlled", true), Map.entry("serialControlled", false),
                Map.entry("expirationRequired", true), Map.entry("shelfLifeDays", 30), Map.entry("hazmat", false),
                Map.entry("temperatureControlled", true), Map.entry("conveyable", true),
                Map.entry("categoryId", category.getString("id"))));
        String items = root + "/items";
        var createdItem = call("POST", items, masterWrite(item));
        var saved = json(createdItem, 201);
        assertThat(saved.getJSONObject("attributes").getString("code")).isEqualTo("SKU-1");
        String path = items + "/" + saved.getString("id");
        String revision = createdItem.headers().firstValue("ETag").orElseThrow();
        assertThat(call("POST", items, masterWrite(item)).statusCode()).isEqualTo(409);
        assertFields(call("POST", API + "/master/tenants/" + other + "/items", masterWrite(item)), "categoryId");
        assertThat(call("GET", API + "/master/tenants/" + other + "/items/" + saved.getString("id"), null)
                .statusCode()).isEqualTo(404);
        assertThat(json(call("GET", items + "?q=ample&status=ACTIVE&page=0&size=1&sort=code", null), 200)
                .getLong("totalElements")).isEqualTo(1);
        item.put("name", "Updated sample");
        var updated = authenticated("PUT", path, masterWrite(item), adminToken, revision);
        assertThat(updated.statusCode()).as(updated.body()).isEqualTo(200);
        assertThat(authenticated("PUT", path, masterWrite(item), adminToken, revision).statusCode()).isEqualTo(412);
        assertThat(authenticated("DELETE", categoryPath, null, adminToken, "\"0\"").statusCode()).isEqualTo(409);
        item.put("lotControlled", false);
        assertFields(call("POST", items, masterWrite(item)), "expirationRequired");
        var correlation = UUID.fromString(updated.headers().firstValue("X-Correlation-ID").orElseThrow());
        assertThat(jdbc.queryForObject("""
                SELECT c.before_values->'attributes'->>'name'
                  FROM audit.audit_event a JOIN audit.entity_change c ON c.event_id = a.id
                 WHERE a.correlation_id = ? AND a.entity_type = 'item_master' AND a.actor_id IS NOT NULL
                   AND c.after_values->'attributes'->>'name' = 'Updated sample'
                """, String.class, correlation)).isEqualTo("Sample item");
        assertThat(authenticated("DELETE", path, null, adminToken,
                updated.headers().firstValue("ETag").orElseThrow()).statusCode()).isEqualTo(204);
        assertThat(json(call("GET", path, null), 200).getString("status")).isEqualTo("INACTIVE");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM master.item_master WHERE id = ?", Long.parseLong(saved.getString("id"))))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    private static String masterWrite(Map<String, ?> fields) {
        return new JSONObject(Map.of("status", "ACTIVE", "attributes", fields)).toString();
    }

    private String masterItem(String root, String code) throws Exception {
        var fields = Map.of("code", code, "name", "Item " + code, "baseUom", "EA", "lotControlled", false,
                "serialControlled", false, "expirationRequired", false, "hazmat", false,
                "temperatureControlled", false, "conveyable", true);
        return root + "/items/" + json(call("POST", root + "/items", masterWrite(fields)), 201).getString("id");
    }

    @Test
    void enforcesUnitPackagingDimensionsAndBarcodeRules() throws Exception {
        long tenant = Long.parseLong(id(create(TENANTS, prefix, "Product attributes test")));
        masterTenants.add(tenant);
        String root = API + "/master/tenants/" + tenant;
        String item = masterItem(root, "ONE");
        String other = masterItem(root, "TWO");
        var units = item + "/uoms";
        assertFields(call("POST", units, masterWrite(Map.of("code", "PK", "name", "Pack", "baseFactor", "0"))),
                "baseFactor");
        assertFields(call("POST", units, masterWrite(Map.of("code", "EA", "name", "Each", "baseFactor", "1"))), "code");
        String unit = json(call("POST", units, masterWrite(
                Map.of("code", "CS", "name", "Case", "baseFactor", "12.000001"))), 201).getString("id");
        assertFields(call("POST", item + "/packaging", masterWrite(Map.of("kind", "CASE", "uomId", unit))), "uomId");
        var integerUnit = masterWrite(Map.of("code", "CS", "name", "Case", "baseFactor", "20"));
        json(authenticated("PUT", units + "/" + unit, integerUnit, adminToken, "\"0\""), 200);
        assertFields(call("POST", item + "/packaging", masterWrite(Map.of("kind", "EACH", "uomId", unit))), "uomId");
        var each = json(call("POST", item + "/packaging", masterWrite(Map.of("kind", "EACH"))), 201);
        assertThat(each.getJSONObject("attributes").isNull("uomId")).isTrue();
        json(call("POST", item + "/packaging", masterWrite(Map.of("kind", "CASE", "uomId", unit))), 201);
        assertFields(call("POST", other + "/packaging", masterWrite(Map.of("kind", "CASE", "uomId", unit))), "uomId");
        String pallet = json(call("POST", units, masterWrite(
                Map.of("code", "PLT", "name", "Pallet", "baseFactor", "501"))), 201).getString("id");
        assertFields(call("POST", item + "/packaging", masterWrite(Map.of("kind", "PALLET", "uomId", pallet))), "uomId");
        json(authenticated("PUT", units + "/" + pallet, masterWrite(
                Map.of("code", "PLT", "name", "Pallet", "baseFactor", "500")), adminToken, "\"0\""), 200);
        json(call("POST", item + "/packaging", masterWrite(Map.of("kind", "PALLET", "uomId", pallet))), 201);
        assertThat(json(call("GET", item + "/quality", null), 200).getJSONArray("findings").toString())
                .doesNotContain("INCOMPLETE_PACKAGING");
        assertThat(json(call("GET", units, null), 200).getLong("totalElements")).isEqualTo(2);
        assertThat(authenticated("DELETE", units + "/" + unit, null, adminToken, "\"1\"").statusCode()).isEqualTo(409);
        var dimensions = Map.<String, Object>of("kind", "EACH", "lengthMm", "101.123456", "widthMm", "40",
                "heightMm", "5", "weightG", "12.9");
        assertThat(json(call("POST", item + "/dimensions", masterWrite(dimensions)), 201)
                .getJSONObject("attributes").getString("lengthMm")).isEqualTo("101.123456");
        assertFields(call("POST", item + "/barcodes", masterWrite(Map.of("kind", "UPC", "value", "036000291451"))), "value");
        json(call("POST", item + "/barcodes", masterWrite(Map.of("kind", "UPC", "value", "036000291452"))), 201);
        assertThat(call("POST", other + "/barcodes", masterWrite(Map.of("kind", "EAN", "value", "0036000291452")))
                .statusCode()).isEqualTo(409);
    }

    @Test
    void validatesWarehouseAssignmentsAndStorageRules() throws Exception {
        String tenant = create(TENANTS, prefix, "Warehouse setup tenant");
        masterTenants.add(Long.parseLong(id(tenant)));
        String company = create(tenant + "/companies", "COMPANY", "Company");
        String warehouse = create(API + "/companies/" + id(company) + "/warehouses", "WEST", "West warehouse");
        String other = create(API + "/companies/" + id(company) + "/warehouses", "EAST", "East warehouse");
        String otherZone = create(API + "/warehouses/" + id(other) + "/zones", "ZONE", "East zone");
        String item = masterItem(API + "/master/tenants/" + id(tenant), "STORAGE");
        String context = item + "/warehouses/" + id(warehouse);
        assertFields(call("POST", context + "/assignments", masterWrite(Map.of("pickMode", "EACH",
                "replenishmentEnabled", false, "defaultZoneId", id(otherZone)))), "defaultZoneId");
        var rule = new java.util.HashMap<String, Object>(Map.of(
                "code", "CHILL", "name", "Chilled storage", "handling", "CHILLED", "hazmatAllowed", false,
                "minTempC", "-2.5", "maxTempC", "6"));
        assertThat(call("POST", context + "/storage-rules", masterWrite(rule)).statusCode()).isEqualTo(409);
        String assignment = json(call("POST", context + "/assignments", masterWrite(
                Map.of("pickMode", "EACH", "replenishmentEnabled", true, "minQuantity", "0", "maxQuantity", "500.5"))),
                201).getString("id");
        rule.put("maxTempC", "-4");
        assertFields(call("POST", context + "/storage-rules", masterWrite(rule)), "maxTempC");
        rule.put("maxTempC", "6");
        var createdRule = call("POST", context + "/storage-rules", masterWrite(rule));
        var record = json(createdRule, 201);
        assertThat(record.getString("warehouseId")).isEqualTo(id(warehouse));
        assertThat(authenticated("DELETE", context + "/assignments/" + assignment, null, adminToken, "\"0\"")
                .statusCode()).isEqualTo(409);
        assertThat(authenticated("DELETE", item, null, adminToken, "\"0\"").statusCode()).isEqualTo(409);
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE master.item_storage_rule SET zone_id = ? WHERE id = ?
                """, Long.parseLong(id(otherZone)), Long.parseLong(record.getString("id"))))
                .isInstanceOf(DataIntegrityViolationException.class);
        var correlation = UUID.fromString(createdRule.headers().firstValue("X-Correlation-ID").orElseThrow());
        assertThat(jdbc.queryForObject("SELECT warehouse_id FROM audit.audit_event WHERE correlation_id = ?",
                Long.class, correlation)).isEqualTo(Long.valueOf(id(warehouse)));
    }

    @Test
    void administersTradingPartnersAddressesAndRoutes() throws Exception {
        String tenant = id(create(TENANTS, prefix, "Partner test tenant"));
        String other = id(create(TENANTS, prefix + "_OTHER", "Cross-tenant address test"));
        masterTenants.add(Long.valueOf(tenant));
        masterTenants.add(Long.valueOf(other));
        String root = API + "/master/tenants/" + tenant;
        String addresses = root + "/addresses";
        String origin = json(call("POST", addresses, masterWrite(Map.of("code", "ORIGIN", "name", "Main dock",
                "line1", "2 Dock Street", "city", "Pune", "countryCode", "in"))), 201).getString("id");
        String destination = json(call("POST", addresses, masterWrite(Map.of("code", "DEST", "name", "Destination",
                "line1", "1 Store Street", "city", "Mumbai", "countryCode", "IN"))), 201).getString("id");
        var contact = new java.util.HashMap<String, Object>(Map.of("code", "PARTNER", "name", "Partner name",
                "contactName", "Warehouse contact", "email", "logistics@example.test", "addressId", origin));
        var supplier = json(call("POST", root + "/suppliers", masterWrite(contact)), 201);
        assertThat(supplier.getJSONObject("attributes").getString("addressId")).isEqualTo(origin);
        var customer = json(call("POST", root + "/customers", masterWrite(contact)), 201);
        var carrier = json(call("POST", root + "/carriers", masterWrite(contact)), 201);
        assertFields(call("POST", API + "/master/tenants/" + other + "/suppliers", masterWrite(contact)), "addressId");
        contact.put("customerId", customer.getString("id"));
        json(call("POST", root + "/stores", masterWrite(contact)), 201);
        assertThat(authenticated("DELETE", root + "/customers/" + customer.getString("id"), null,
                adminToken, "\"0\"").statusCode()).isEqualTo(409);
        var fields = new java.util.HashMap<String, Object>(Map.of("code", "DAILY", "name", "Daily route",
                "originAddressId", origin, "destinationAddressId", origin, "carrierId", carrier.getString("id")));
        assertFields(call("POST", root + "/routes", masterWrite(fields)), "destinationAddressId");
        fields.put("destinationAddressId", destination);
        var route = json(call("POST", root + "/routes", masterWrite(fields)), 201);
        fields.put("name", "Daily distribution");
        assertThat(json(authenticated("PUT", root + "/routes/" + route.getString("id"), masterWrite(fields),
                adminToken, "\"0\""), 200).getJSONObject("attributes").getString("name")).isEqualTo("Daily distribution");
        assertThat(authenticated("DELETE", addresses + "/" + destination, null, adminToken, "\"0\"")
                .statusCode()).isEqualTo(409);
        assertThat(json(call("GET", root + "/suppliers?q=logistics", null), 200).getLong("totalElements")).isEqualTo(1);
    }

    @Test
    void managesReasonCodesAndReportsDeterministicQualityAndItemHistory() throws Exception {
        String tenant = id(create(TENANTS, prefix, "Quality test tenant"));
        masterTenants.add(Long.valueOf(tenant));
        String root = API + "/master/tenants/" + tenant;
        String item = masterItem(root, "INCOMPLETE");
        var findings = json(call("GET", item + "/quality", null), 200);
        assertThat(findings.getString("method")).isEqualTo("DETERMINISTIC");
        assertThat(findings.getJSONArray("findings").toString()).contains(
                "MISSING_DIMENSIONS", "INCOMPLETE_PACKAGING", "MISSING_WAREHOUSE_CONFIGURATION");
        json(call("POST", item + "/dimensions", masterWrite(Map.of(
                "kind", "EACH", "lengthMm", "10", "widthMm", "20", "heightMm", "30", "weightG", "51.2"))), 201);
        json(call("POST", item + "/packaging", masterWrite(Map.of("kind", "EACH"))), 201);
        assertThat(json(call("GET", item + "/quality", null), 200).getJSONArray("findings").toString())
                .doesNotContain("MISSING_DIMENSIONS", "INCOMPLETE_PACKAGING");
        jdbc.update("""
                INSERT INTO master.item_uom (tenant_id, item_id, code, name, status, base_factor)
                VALUES (?, ?, 'EA', 'Legacy conversion', 'ACTIVE', 2)
                """, Long.valueOf(tenant), Long.valueOf(id(item)));
        assertThat(json(call("GET", item + "/quality", null), 200).getJSONArray("findings").toString())
                .contains("INVALID_UOM_CONVERSION");
        String reasons = root + "/reason-codes";
        var reason = new java.util.HashMap<String, Object>(Map.of(
                "code", "EXCEPTION", "name", "Stock correction", "transactionType", "ADJUSTMENT", "requiresComment", true));
        var saved = json(call("POST", reasons, masterWrite(reason)), 201);
        assertThat(call("POST", reasons, masterWrite(reason)).statusCode()).isEqualTo(409);
        reason.put("transactionType", "HOLD");
        json(call("POST", reasons, masterWrite(reason)), 201);
        assertThat(authenticated("DELETE", reasons + "/" + saved.getString("id"), null, adminToken, "\"0\"")
                .statusCode()).isEqualTo(204);
        var history = json(call("GET", API + "/audit/events?tenantId=" + tenant + "&masterItemId=" + id(item), null), 200);
        assertThat(history.getLong("totalElements")).isEqualTo(3);
        assertThat(history.getJSONArray("items").toString()).contains("item_master", "item_packaging", "item_dimension")
                .doesNotContain("reason_code");
    }

    @Test
    void createsReadsUpdatesAndDeletesEveryLevel() throws Exception {
        String tenant = create(TENANTS, prefix, "Tenant");
        String company = create(tenant + "/companies", "COMPANY", "Company");
        String warehouse = create(API + "/companies/" + id(company) + "/warehouses", "DOCK", "Warehouse");
        String zone = create(API + "/warehouses/" + id(warehouse) + "/zones", "ZONE", "Zone");
        String location = create(zone + "/locations", "BIN", "Location");

        for (String path : created) {
            JSONObject item = json(call("GET", path, null), 200);
            assertThat(item.getString("id")).isEqualTo(id(path));
            json(call("PUT", path, requestBody(item.getString("code"), "  Updated name  ")), 200);
            assertThat(json(call("GET", path, null), 200).getString("name")).isEqualTo("Updated name");
        }

        assertThat(json(call("GET", zone + "/locations", null), 200).getLong("totalElements")).isEqualTo(1);
        var conflict = json(call("DELETE", zone, null), 409);
        assertThat(conflict.getString("detail")).contains("child records");
        assertThat(call("DELETE", location, null).statusCode()).isEqualTo(204);
        assertThat(call("GET", location, null).statusCode()).isEqualTo(404);
        for (String path : created.reversed()) {
            if (!path.equals(location)) {
                assertThat(call("DELETE", path, null).statusCode()).isEqualTo(204);
            }
        }
    }

    @Test
    void validatesInputsAndReturnsProblemDetails() throws Exception {
        var invalid = call("POST", TENANTS, requestBody("invalid code", "  "));
        assertThat(invalid.headers().firstValue("Content-Type").orElseThrow()).contains("application/problem+json");
        assertFields(invalid, "code", "name");
        assertFields(call("GET", TENANTS + "?page=-1&size=101", null), "page", "size");
        assertFields(call("GET", TENANTS + "?page=2147483647", null), "page");
        assertThat(json(call("GET", TENANTS + "/0", null), 400).getJSONObject("errors").has("id")).isTrue();
        assertThat(call("GET", TENANTS + "/text", null).statusCode()).isEqualTo(400);
        assertThat(call("POST", TENANTS, "{").statusCode()).isEqualTo(400);

        String tenant = create(TENANTS, prefix, "Tenant");
        assertFields(call("POST", tenant + "/companies", requestBody("!", "")), "code", "name");
        assertThat(call("GET", TENANTS + "/" + Long.MAX_VALUE, null).statusCode()).isEqualTo(404);
    }

    @Test
    void paginatesAndEnforcesScopesInTheApiAndDatabase() throws Exception {
        String tenant = create(TENANTS, prefix, "Tenant");
        String otherTenant = create(TENANTS, prefix + "_OTHER", "Other tenant");
        String company = create(tenant + "/companies", "B", "Company B");
        create(tenant + "/companies", "A", "Company A");
        create(otherTenant + "/companies", "B", "Other company B");

        String companies = tenant + "/companies";
        JSONObject firstPage = json(call("GET", companies + "?size=1", null), 200);
        assertThat(firstPage.getInt("page")).isZero();
        assertThat(firstPage.getInt("size")).isEqualTo(1);
        assertThat(firstPage.getLong("totalElements")).isEqualTo(2);
        assertThat(firstPage.getInt("totalPages")).isEqualTo(2);
        assertThat(firstPage.getJSONArray("items").getJSONObject(0).getString("code")).isEqualTo("A");
        assertThat(json(call("GET", companies + "?page=1&size=1", null), 200)
                .getJSONArray("items").getJSONObject(0).getString("code")).isEqualTo("B");
        assertThat(json(call("POST", companies, requestBody("B", "Duplicate")), 409)
                .getString("detail")).contains("already in use");
        assertThat(call("PUT", otherTenant + "/companies/" + id(company), requestBody("B", "Wrong scope"))
                .statusCode()).isEqualTo(404);

        String warehouses = API + "/companies/" + id(company) + "/warehouses";
        String firstWarehouse = create(warehouses, "FIRST", "First warehouse");
        String secondWarehouse = create(warehouses, "SECOND", "Second warehouse");
        String firstZones = API + "/warehouses/" + id(firstWarehouse) + "/zones";
        String secondZones = API + "/warehouses/" + id(secondWarehouse) + "/zones";
        String firstZone = create(firstZones, "PICK", "Picking");
        String alternateZone = create(firstZones, "OTHER", "Other zone");
        String secondZone = create(secondZones, "PICK", "Another picking zone");
        create(firstZone + "/locations", "A01", "Aisle 01");
        assertThat(call("POST", alternateZone + "/locations", requestBody("A01", "Duplicate slot"))
                .statusCode()).isEqualTo(409);
        assertThat(call("GET", firstZones + "/" + id(secondZone) + "/locations", null).statusCode()).isEqualTo(404);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO facility.location_master (warehouse_id, zone_id, code, name)
                VALUES (?, ?, 'MISMATCH', 'Outside zone')
                """, Long.valueOf(id(firstWarehouse)), Long.valueOf(id(secondZone))))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void recordsBeforeAndAfterAndRejectsAStaleWrite() throws Exception {
        String tenant = create(TENANTS, prefix, "Original name");
        var firstRead = call("GET", tenant, null);
        String version = firstRead.headers().firstValue("ETag").orElseThrow();
        assertThat(authenticated("PUT", tenant, requestBody(prefix, "Missing condition"), adminToken, null)
                .statusCode()).isEqualTo(428);
        var updated = authenticated("PUT", tenant, requestBody(prefix, "New name"), adminToken, version);
        assertThat(updated.statusCode()).isEqualTo(200);
        assertThat(authenticated("PUT", tenant, requestBody(prefix, "Stale edit"), adminToken, version)
                .statusCode()).isEqualTo(412);
        var correlation = java.util.UUID.fromString(updated.headers().firstValue("X-Correlation-ID").orElseThrow());
        assertThat(jdbc.queryForObject("""
                SELECT change.before_values->>'name' FROM audit.audit_event event
                JOIN audit.entity_change change ON change.event_id = event.id
                WHERE event.correlation_id = ? AND event.action = 'UPDATE'
                  AND event.entity_id = ? AND event.tenant_id = event.entity_id AND event.actor_id IS NOT NULL
                  AND change.after_values->>'name' = 'New name'
                """, String.class, correlation, Long.valueOf(id(tenant)))).isEqualTo("Original name");
        var history = json(call("GET", API + "/audit/events?size=100", null), 200);
        assertThat(history.getJSONArray("items").toString()).contains(correlation.toString());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "WAREHOUSE_TEST_VIEWER_TOKEN", matches = ".+")
    void findsIamRolesByLiteralCodeOrNameBeforePaginating() throws Exception {
        String roles = API + "/iam/roles";
        var code = json(call("GET", roles + "?size=1&q=warehouse_viewer", null), 200);
        assertThat(code.getLong("totalElements")).isEqualTo(1);
        assertThat(code.getJSONArray("items").getJSONObject(0).getString("code")).isEqualTo("WAREHOUSE_VIEWER");
        assertThat(json(call("GET", roles + "?size=1&page=1&q=warehouse_viewer", null), 200)
                .getJSONArray("items").length()).isZero();
        var name = json(call("GET", roles + "?q=Warehouse%20Viewer", null), 200);
        assertThat(name.getJSONArray("items").toString()).contains("WAREHOUSE_VIEWER");
        assertThat(json(call("GET", roles + "?q=WAREHOUSE%25VIEWER", null), 200)
                .getLong("totalElements")).isZero();
        assertThat(authenticated("GET", roles + "?q=warehouse_viewer", null, System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN"), null)
                .statusCode()).isEqualTo(403);
    }

    @Test
    void rejectsAnAccessTokenWithAnInvalidSignature() throws Exception {
        int start = adminToken.lastIndexOf('.') + 1;
        String tampered = adminToken.substring(0, start) + (adminToken.charAt(start) == 'A' ? 'B' : 'A')
                + adminToken.substring(start + 1);
        assertThat(authenticated("GET", TENANTS, null, tampered, null).statusCode()).isEqualTo(401);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "WAREHOUSE_TEST_EXPIRED_TOKEN", matches = ".+")
    void rejectsAnExpiredKeycloakAccessToken() throws Exception {
        String expired = System.getenv("WAREHOUSE_TEST_EXPIRED_TOKEN");
        assertThat(authenticated("GET", TENANTS, null, expired, null).statusCode()).isEqualTo(401);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "WAREHOUSE_TEST_OTHER_AUDIENCE_TOKEN", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "WAREHOUSE_TEST_OTHER_ISSUER_TOKEN", matches = ".+")
    void rejectsRealTokensForAnotherAudienceAndIssuer() throws Exception {
        assertThat(authenticated("GET", TENANTS, null, System.getenv("WAREHOUSE_TEST_OTHER_AUDIENCE_TOKEN"), null)
                .statusCode()).isEqualTo(401);
        assertThat(authenticated("GET", TENANTS, null, System.getenv("WAREHOUSE_TEST_OTHER_ISSUER_TOKEN"), null)
                .statusCode()).isEqualTo(401);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "WAREHOUSE_TEST_VIEWER_TOKEN", matches = ".+")
    void enforcesViewerAssignmentsAcrossWarehousesAndTenants() throws Exception {
        String viewerToken = System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN");
        String payload = new String(Base64.getUrlDecoder().decode(viewerToken.split("\\.")[1]),
                java.nio.charset.StandardCharsets.UTF_8);
        String subject = new JSONObject(payload).getString("sub");
        var users = json(call("GET", API + "/iam/users?size=100", null), 200).getJSONArray("items");
        String viewerId = null;
        for (int index = 0; index < users.length(); index++) {
            var user = users.getJSONObject(index);
            if (subject.equals(user.getString("subject"))) viewerId = user.getString("id");
        }
        if (viewerId == null) {
            viewerId = json(call("POST", API + "/iam/users", new JSONObject(
                    Map.of("subject", subject, "displayName", "Integration viewer")).toString()), 201).getString("id");
        }
        String viewerRole = null;
        for (int page = 0; viewerRole == null; page++) {
            var response = json(call("GET", API + "/iam/roles?size=100&page=" + page, null), 200);
            var roles = response.getJSONArray("items");
            for (int index = 0; index < roles.length(); index++) {
                var role = roles.getJSONObject(index);
                if ("WAREHOUSE_VIEWER".equals(role.getString("code"))) viewerRole = role.getString("id");
            }
            if ((page+1L)*response.getInt("size") >= response.getLong("totalElements")) break;
        }
        assertThat(viewerRole).isNotNull();
        String tenant = create(TENANTS, prefix, "Viewer tenant");
        String otherTenant = create(TENANTS, prefix + "_OTHER", "Hidden tenant");
        String company = create(tenant + "/companies", "COMPANY", "Company");
        String warehouses = API + "/companies/" + id(company) + "/warehouses";
        String assigned = create(warehouses, "FIRST", "Assigned");
        String forbidden = create(warehouses, "SECOND", "Forbidden");
        String grants = API + "/iam/users/" + viewerId + "/grants";
        String viewerPath = API + "/iam/users/" + viewerId;
        String activeProfile = new JSONObject(Map.of("displayName", "Integration viewer", "enabled", true)).toString();
        json(call("PUT", viewerPath, activeProfile), 200);
        assertThat(call("POST", grants, new JSONObject(Map.of("roleId", viewerRole, "tenantId", id(otherTenant),
                "warehouseId", id(assigned))).toString()).statusCode()).isEqualTo(400);
        String grantId = json(call("POST", grants, new JSONObject(Map.of("roleId", viewerRole,
                "warehouseId", id(assigned))).toString()), 201).getString("id");
        try {
            masterTenants.add(Long.parseLong(id(tenant)));
            String master = API + "/master/tenants/" + id(tenant);
            String scopedItem = masterItem(master, "SCOPED");
            String hiddenItem = masterItem(master, "HIDDEN");
            String assignments = scopedItem + "/warehouses/" + id(assigned) + "/assignments";
            var assignmentFields = masterWrite(Map.of("pickMode", "EACH", "replenishmentEnabled", false));
            json(call("POST", assignments, assignmentFields), 201);
            String scopedList = master + "/items?warehouseContext=" + id(assigned);
            assertThat(json(authenticated("GET", scopedList, null, viewerToken, null), 200)
                    .getJSONArray("items").getJSONObject(0).getString("id")).isEqualTo(id(scopedItem));
            assertThat(authenticated("GET", hiddenItem + "?warehouseContext=" + id(assigned), null, viewerToken, null)
                    .statusCode()).isEqualTo(404);
            assertThat(authenticated("GET", master + "/items?warehouseContext=" + id(forbidden), null, viewerToken, null)
                    .statusCode()).isEqualTo(403);
            assertThat(authenticated("GET", API + "/master/tenants/" + id(otherTenant)
                    + "/items?warehouseContext=" + id(assigned), null, viewerToken, null).statusCode()).isEqualTo(403);
            assertThat(authenticated("POST", assignments, assignmentFields, viewerToken, null).statusCode()).isEqualTo(403);
            String assignedZones = API + "/warehouses/" + id(assigned) + "/zones";
            String inbound = API + "/inbound/tenants/" + id(tenant) + "/warehouses/";
            assertThat(authenticated("GET", inbound + id(assigned) + "/inventory-balances", null, viewerToken, null)
                    .statusCode()).isEqualTo(200);
            assertThat(authenticated("GET", inbound + id(forbidden) + "/inventory-balances", null, viewerToken, null)
                    .statusCode()).isEqualTo(403);
            assertThat(authenticated("POST", inbound + id(assigned) + "/putaway-requests",
                    "{\"balanceId\":1}", viewerToken, null).statusCode()).isEqualTo(403);
            assertThat(authenticated("GET", assignedZones, null, viewerToken, null).statusCode()).isEqualTo(200);
            assertThat(authenticated("GET", API + "/warehouses/" + id(forbidden) + "/zones", null, viewerToken, null)
                    .statusCode()).isEqualTo(403);
            assertThat(authenticated("GET", otherTenant, null, viewerToken, null).statusCode()).isEqualTo(403);
            assertThat(authenticated("POST", assignedZones, requestBody("ZONE", "Restricted"), viewerToken, null)
                    .statusCode()).isEqualTo(403);
            assertThat(authenticated("GET", API + "/iam/users", null, viewerToken, null).statusCode()).isEqualTo(403);
            assertThat(json(authenticated("GET", warehouses, null, viewerToken, null), 200).getLong("totalElements"))
                    .isEqualTo(1);
            assertThat(json(authenticated("GET", API + "/me/warehouses", null, viewerToken, null), 200)
                    .getJSONArray("items").getJSONObject(0).getString("id")).isEqualTo(id(assigned));

            String disabled = new JSONObject(Map.of("displayName", "Integration viewer", "enabled", false)).toString();
            assertThat(call("PUT", viewerPath, disabled).statusCode()).isEqualTo(200);
            var rejected = authenticated("GET", assignedZones, null, viewerToken, null);
            assertThat(rejected.statusCode()).isEqualTo(403);
            assertThat(authenticated("GET", scopedList, null, viewerToken, null).statusCode()).isEqualTo(403);
            assertThat(jdbc.queryForObject("""
                    SELECT actor_id FROM audit.security_event WHERE correlation_id = ? AND action = 'ACCESS_DENIED'
                    """, Long.class, UUID.fromString(rejected.headers().firstValue("X-Correlation-ID").orElseThrow())))
                    .isEqualTo(Long.valueOf(viewerId));
            assertThat(call("PUT", viewerPath, activeProfile).statusCode()).isEqualTo(200);
            assertThat(authenticated("GET", assignedZones, null, viewerToken, null).statusCode()).isEqualTo(200);

            assertThat(call("DELETE", grants + "/" + grantId, null).statusCode()).isEqualTo(204);
            assertThat(authenticated("GET", assignedZones, null, viewerToken, null).statusCode()).isEqualTo(403);
            assertThat(authenticated("GET", scopedList, null, viewerToken, null).statusCode()).isEqualTo(403);
        } finally {
            assertThat(call("PUT", viewerPath, activeProfile).statusCode()).isEqualTo(200);
            assertThat(call("DELETE", grants + "/" + grantId, null).statusCode()).isIn(204, 404);
        }
    }

    private String create(String path, String code, String name) throws Exception {
        var response = call("POST", path, requestBody(code, name));
        JSONObject item = json(response, 201);
        String itemPath = path + "/" + item.getString("id");
        created.add(itemPath);
        assertThat(URI.create(response.headers().firstValue("Location").orElseThrow()).getPath()).isEqualTo(itemPath);
        return itemPath;
    }

    private HttpResponse<String> call(String method, String path, String body) throws Exception {
        String version = method.equals("PUT") ? authenticated("GET", path, null, adminToken, null)
                .headers().firstValue("ETag").orElse("\"0\"") : null;
        return authenticated(method, path, body, adminToken, version);
    }

    private HttpResponse<String> authenticated(String method, String path, String body, String token, String ifMatch)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + token);
        if (ifMatch != null) request.header("If-Match", ifMatch);
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        return client.send(request.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static JSONObject json(HttpResponse<String> response, int status) throws Exception {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        return new JSONObject(response.body());
    }

    private static void assertFields(HttpResponse<String> response, String... fields) throws Exception {
        JSONObject errors = json(response, 400).getJSONObject("errors");
        assertThat(errors.length()).isEqualTo(fields.length);
        for (String field : fields) {
            assertThat(errors.has(field)).as("Validation error for %s", field).isTrue();
        }
    }

    private static String id(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private static String requestBody(String code, String name) {
        return new JSONObject(Map.of("code", code, "name", name)).toString();
    }
}
