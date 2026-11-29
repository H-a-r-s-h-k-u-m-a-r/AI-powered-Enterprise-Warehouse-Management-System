package com.warehouseos;

import org.springframework.test.context.DynamicPropertyRegistry;

final class PostgresTestDatabase {

    private PostgresTestDatabase() {
    }

    static void require(DynamicPropertyRegistry registry) {
        String url = System.getenv("WAREHOUSE_DB_URL");
        if (url == null || !url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/warehouse_os_test")) {
            throw new IllegalStateException("Start the isolated loopback warehouse_os_test database before testing.");
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.flyway.url", () -> url);
        registry.add("spring.datasource.hikari.minimum-idle", () -> 0);
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> 3);
        registry.add("warehouse.operations.worker-enabled", () -> false);
    }
}
