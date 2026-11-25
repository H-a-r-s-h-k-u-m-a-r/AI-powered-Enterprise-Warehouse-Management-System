package com.warehouseos;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "WAREHOUSE_TEST_POSTGRES", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
class EnterpriseFoundationTest {

    private static final String API = "/api/v1";
    private static final String TENANTS = API + "/tenants";

    @Autowired
    private JdbcTemplate jdbc;

    @LocalServerPort
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final ArrayList<String> created = new ArrayList<>();
    private final String prefix = "TEST_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);

    @BeforeEach
    void requireDedicatedDatabase() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class))
                .as("Use local-postgres.ps1 -TestDatabase for tests that write records")
                .isEqualTo("warehouse_os_test");
    }

    @AfterEach
    void removeCreatedRecords() throws Exception {
        try {
            for (String path : created.reversed()) {
                assertThat(call("DELETE", path, null).statusCode()).isIn(204, 404);
            }
        } finally {
            client.close();
        }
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

    private String create(String path, String code, String name) throws Exception {
        var response = call("POST", path, requestBody(code, name));
        JSONObject item = json(response, 201);
        String itemPath = path + "/" + item.getString("id");
        created.add(itemPath);
        assertThat(URI.create(response.headers().firstValue("Location").orElseThrow()).getPath()).isEqualTo(itemPath);
        return itemPath;
    }

    private HttpResponse<String> call(String method, String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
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
