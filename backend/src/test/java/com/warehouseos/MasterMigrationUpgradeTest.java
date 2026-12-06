package com.warehouseos;

import java.sql.DriverManager;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "WAREHOUSE_TEST_POSTGRES", matches = "true")
@EnabledIfEnvironmentVariable(named = "WAREHOUSE_UPGRADE_ADMIN_PASSWORD", matches = ".+")
class MasterMigrationUpgradeTest {

    @Test
    void upgradesV2CatalogAndRetainsExistingRows() throws Exception {
        String testDatabase = System.getenv("WAREHOUSE_DB_URL");
        assertThat(testDatabase).matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/warehouse_os_test");
        String server = testDatabase.substring(0, testDatabase.lastIndexOf('/') + 1);
        String database = "warehouse_os_upgrade_" + UUID.randomUUID().toString().substring(0, 8);
        String user = System.getenv("WAREHOUSE_MIGRATION_USER");
        String password = System.getenv("WAREHOUSE_MIGRATION_PASSWORD");
        assertThat(user).isEqualTo("warehouse_app");
        String url = server + database;
        try (var admin = DriverManager.getConnection(server + "postgres", "warehouse_local_admin",
                System.getenv("WAREHOUSE_UPGRADE_ADMIN_PASSWORD")); var ddl = admin.createStatement()) {
            ddl.executeUpdate("CREATE DATABASE " + database + " OWNER warehouse_app");
            try {
                ddl.executeUpdate("REVOKE CONNECT ON DATABASE " + database + " FROM PUBLIC");
                var baseline = Flyway.configure().dataSource(url, user, password).schemas("warehouseos_meta")
                        .target(MigrationVersion.fromVersion("2")).load();
                baseline.migrate();
                assertThat(baseline.info().current().getVersion().getVersion()).isEqualTo("2");
                try (var owner = DriverManager.getConnection(url, user, password); var sql = owner.createStatement()) {
                    sql.executeUpdate("INSERT INTO tenant.tenant_master (code, name) VALUES ('UPGRADE', 'Preserved tenant')");
                    sql.executeUpdate("""
                            INSERT INTO tenant.company_master (tenant_id, code, name)
                            SELECT id, 'UPGRADE', 'Preserved company' FROM tenant.tenant_master WHERE code = 'UPGRADE'
                            """);
                    sql.executeUpdate("""
                            INSERT INTO facility.warehouse_master (company_id, code, name)
                            SELECT id, 'UPGRADE', 'Preserved warehouse' FROM tenant.company_master WHERE code = 'UPGRADE'
                            """);
                }
                var beforePolicyUpgrade = Flyway.configure().dataSource(url, user, password).schemas("warehouseos_meta")
                        .target(MigrationVersion.fromVersion("78")).load();
                beforePolicyUpgrade.migrate();
                try (var owner = DriverManager.getConnection(url, user, password); var sql = owner.createStatement()) {
                    sql.executeUpdate("""
                            INSERT INTO config.operating_warehouse(tenant_id,warehouse_id,company_id)
                            SELECT c.tenant_id,w.id,c.id FROM facility.warehouse_master w JOIN tenant.company_master c ON c.id=w.company_id
                            WHERE w.code='UPGRADE' ON CONFLICT DO NOTHING
                            """);
                    sql.executeUpdate("""
                            INSERT INTO iam.user_profile(issuer,subject,display_name)
                            VALUES ('http://127.0.0.1/upgrade', 'seeded-strategy-actor', 'Upgrade verifier')
                            """);
                    sql.executeUpdate("""
                            INSERT INTO putaway.putaway_strategy(tenant_id,warehouse_id,code,ordering,status,version,actor_id)
                            SELECT w.tenant_id,w.warehouse_id,previous.code,previous.ordering,previous.status,previous.version,actor.id
                            FROM config.operating_warehouse w JOIN facility.warehouse_master catalog ON catalog.id=w.warehouse_id
                            CROSS JOIN iam.user_profile actor CROSS JOIN (VALUES
                                (1,'OLD','PRIORITY','INACTIVE',1), (2,'CURRENT','CONSOLIDATE','ACTIVE',0)
                            ) previous(ordinal,code,ordering,status,version)
                            WHERE catalog.code='UPGRADE' AND actor.subject='seeded-strategy-actor'
                            ORDER BY previous.ordinal
                            """);
                    sql.executeUpdate("""
                            INSERT INTO config.policy_draft(tenant_id,warehouse_id,family,base_revision,payload,created_by,creation_correlation_id)
                            SELECT w.tenant_id,w.warehouse_id,'SHIPPING',0,'{"allowPartial":false}'::jsonb, actor.id,gen_random_uuid()
                            FROM config.operating_warehouse w JOIN facility.warehouse_master catalog ON catalog.id=w.warehouse_id
                            CROSS JOIN iam.user_profile actor
                            WHERE catalog.code='UPGRADE' AND actor.subject='seeded-strategy-actor'
                            """);
                }
                var upgraded = Flyway.configure().dataSource(url, user, password).schemas("warehouseos_meta").load();
                upgraded.migrate();
                upgraded.validate();
                try (var owner = DriverManager.getConnection(url, user, password); var sql = owner.createStatement()) {
                    try (var preserved = sql.executeQuery("""
                            SELECT warehouse.name, company.name, tenant.name FROM facility.warehouse_master warehouse
                            JOIN tenant.company_master company ON company.id = warehouse.company_id
                            JOIN tenant.tenant_master tenant ON tenant.id = company.tenant_id
                            WHERE warehouse.code = 'UPGRADE'
                            """)) {
                        assertThat(preserved.next()).isTrue();
                        assertThat(preserved.getString(1)).isEqualTo("Preserved warehouse");
                        assertThat(preserved.getString(2)).isEqualTo("Preserved company");
                        assertThat(preserved.getString(3)).isEqualTo("Preserved tenant");
                        assertThat(preserved.next()).isFalse();
                    }
                    try (var tables = sql.executeQuery("""
                            SELECT count(*) FROM information_schema.tables
                            WHERE table_schema = 'master' AND table_type = 'BASE TABLE'
                            """)) {
                        assertThat(tables.next()).isTrue();
                        assertThat(tables.getInt(1)).isEqualTo(15);
                    }
                    try (var outbound = sql.executeQuery("""
                            SELECT count(*) AS tables,
                                NOT has_table_privilege('warehouse_runtime','outbound.order_status_history','UPDATE') AS immutable,
                                NOT (has_column_privilege('warehouse_runtime','outbound.order_fulfillment','allocated_quantity','UPDATE')
                                  OR has_column_privilege('warehouse_runtime','outbound.order_fulfillment','picked_quantity','UPDATE')
                                  OR has_column_privilege('warehouse_runtime','outbound.order_fulfillment','packed_quantity','UPDATE'))
                                    AS execution_protected,
                                has_function_privilege('warehouse_runtime','wave.apply_outbound_allocation(bigint,bigint,bigint,bigint,boolean)','EXECUTE')
                                  AND has_function_privilege('warehouse_runtime','picking.apply_confirmation(bigint,bigint,bigint)','EXECUTE')
                                  AND has_function_privilege('warehouse_runtime','packing.apply_content(bigint,bigint,bigint,boolean)','EXECUTE')
                                    AS controlled_execution
                            FROM information_schema.tables WHERE table_schema='outbound' AND table_type='BASE TABLE'
                            """)) {
                        assertThat(outbound.next()).isTrue();
                        assertThat(outbound.getInt("tables")).isEqualTo(19);
                        assertThat(outbound.getBoolean("immutable")).isTrue();
                        assertThat(outbound.getBoolean("execution_protected")).isTrue();
                        assertThat(outbound.getBoolean("controlled_execution")).isTrue();
                    }
                    try (var operations = sql.executeQuery("""
                            SELECT to_regclass('scheduler.job_execution') IS NOT NULL AS execution_queue,
                                   to_regclass('event.outbox_delivery') IS NOT NULL AS delivery_queue,
                                   NOT has_table_privilege('warehouse_runtime','integration.message_payload','UPDATE') AS payload_locked,
                                   NOT has_table_privilege('warehouse_runtime','monitoring.alert_history','DELETE') AS alert_history_locked,
                                   NOT has_table_privilege('warehouse_runtime','event.outbox_event','UPDATE') AS outbox_locked
                            """)) {
                        assertThat(operations.next()).isTrue();
                        for (String field : new String[] {"execution_queue", "delivery_queue", "payload_locked", "alert_history_locked", "outbox_locked"}) {
                            assertThat(operations.getBoolean(field)).as(field).isTrue();
                        }
                    }
                    try (var policies = sql.executeQuery("""
                            SELECT s.code,s.status,s.version,s.revision,
                                NOT has_column_privilege('warehouse_runtime','putaway.putaway_strategy','revision','UPDATE') AS immutable
                            FROM putaway.putaway_strategy s JOIN facility.warehouse_master w ON w.id=s.warehouse_id
                            WHERE w.code='UPGRADE' ORDER BY s.revision
                            """)) {
                        assertThat(policies.next()).isTrue();
                        assertThat(policies.getString("code")).isEqualTo("OLD");
                        assertThat(policies.getString("status")).isEqualTo("INACTIVE");
                        assertThat(policies.getInt("version")).isEqualTo(1);
                        assertThat(policies.getInt("revision")).isEqualTo(1);
                        assertThat(policies.getBoolean("immutable")).isTrue();
                        assertThat(policies.next()).isTrue();
                        assertThat(policies.getString("code")).isEqualTo("CURRENT");
                        assertThat(policies.getString("status")).isEqualTo("ACTIVE");
                        assertThat(policies.getInt("version")).isZero();
                        assertThat(policies.getInt("revision")).isEqualTo(2);
                        assertThat(policies.next()).isFalse();
                    }
                    try (var draft = sql.executeQuery("""
                            SELECT d.status, d.policy_key, d.payload->>'allowPartial' AS allow_partial
                            FROM config.policy_draft d JOIN facility.warehouse_master w ON w.id=d.warehouse_id
                            WHERE w.code='UPGRADE' AND d.family='SHIPPING'
                            """)) {
                        assertThat(draft.next()).isTrue();
                        assertThat(draft.getString("status")).isEqualTo("DRAFT");
                        assertThat(draft.getString("policy_key")).isEmpty();
                        assertThat(draft.getString("allow_partial")).isEqualTo("false");
                        assertThat(draft.next()).isFalse();
                    }
                }
                assertThat(upgraded.info().current().getVersion().getVersion()).isEqualTo("79");
            } finally {
                ddl.executeUpdate("DROP DATABASE " + database);
            }
        }
    }
}
