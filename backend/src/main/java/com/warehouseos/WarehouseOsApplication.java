package com.warehouseos;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class WarehouseOsApplication {

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("migrate-release-database")) {
            migrateReleaseDatabase();
            return;
        }
        SpringApplication.run(WarehouseOsApplication.class, args);
    }

    private static void migrateReleaseDatabase() {
        var expected = MigrationVersion.fromVersion(required("WAREHOUSE_RELEASE_SCHEMA_VERSION"));
        var flyway = Flyway.configure()
                .dataSource(required("WAREHOUSE_RELEASE_DB_URL"), required("WAREHOUSE_RELEASE_DB_USER"),
                        required("WAREHOUSE_RELEASE_DB_PASSWORD"))
                .defaultSchema("warehouseos_meta")
                .cleanDisabled(true)
                .load();
        var latest = flyway.info().all();
        if (latest.length == 0 || !expected.equals(latest[latest.length - 1].getVersion())) {
            throw new IllegalStateException("Release migration manifest does not match the requested schema version.");
        }
        flyway.migrate();
        flyway.validate();
        if (!expected.equals(flyway.info().current().getVersion())) {
            throw new IllegalStateException("Release database did not reach the requested schema version.");
        }
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required.");
        return value;
    }
}
