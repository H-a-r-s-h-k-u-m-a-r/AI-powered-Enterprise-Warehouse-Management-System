package com.warehouseos.support;

import java.util.List;
import java.util.Map;

import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;

import static com.warehouseos.inbound.OpsDatabase.invalid;
import static com.warehouseos.inbound.OpsDatabase.v;

final class SupportSource {
    private SupportSource() {}

    enum Entity {
        ASN("inbound.asn", "inbound.read"),
        TASK("task.work_task", "execution.read"),
        RECONCILIATION("inventory.reconciliation_session", "inventory.reconcile"),
        ORDER("outbound.outbound_order", "outbound.read"),
        WAVE("wave.wave_header", "wave.read"),
        SHIPMENT("shipping.shipment", "shipping.read"),
        LOAD("loading.load_header", "shipping.read"),
        TRAILER_VISIT("yard.trailer_visit", "shipping.read"),
        JOB_EXECUTION("scheduler.job_execution", "console.read"),
        INTEGRATION_MESSAGE("integration.message", "integration.read"),
        DELIVERY("event.outbox_delivery", "integration.read"),
        AUTOMATION_FINDING("automation.exception", "automation.diagnose");

        final String table;
        final String permission;

        Entity(String table, String permission) {
            this.table = table;
            this.permission = permission;
        }
    }

    enum Origin { MANUAL, COPILOT, ALERT, FINDING, INTEGRATION }

    record Reference(String key, String permission, Entity entity, Long entityId) {}

    static Reference resolve(OpsDatabase db, Scope scope, Origin origin, Long sourceId, String code,
                             Entity entity, Long entityId) {
        if ((entity == null) != (entityId == null)) throw invalid("Supply both the affected record type and ID.");
        if (entity != null) requireRecord(db, scope, entity.table, entity.permission, entityId);

        return switch (origin) {
            case MANUAL, COPILOT -> {
                if (sourceId != null || code != null) throw invalid("This report type has no external source ID.");
                yield new Reference(null, null, entity, entityId);
            }
            case ALERT -> {
                noCode(code);
                requireRecord(db, scope, "monitoring.alert", "console.read", sourceId);
                yield new Reference(sourceId.toString(), "console.read", entity, entityId);
            }
            case INTEGRATION -> {
                noCode(code);
                if (entity != null && (entity != Entity.INTEGRATION_MESSAGE || !entityId.equals(sourceId))) {
                    throw invalid("Use the failed message as the affected record.");
                }
                requireRecord(db, scope, Entity.INTEGRATION_MESSAGE.table, Entity.INTEGRATION_MESSAGE.permission, sourceId);
                var message = db.one("""
                        SELECT status FROM integration.message
                        WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id
                        """, scope, v("id", sourceId), "Integration message");
                if (!List.of("DEAD_LETTER", "FAILED").contains(message.get("status"))) {
                    throw invalid("Select a failed integration transaction.");
                }
                yield new Reference(sourceId.toString(), "integration.read", Entity.INTEGRATION_MESSAGE, sourceId);
            }
            case FINDING -> {
                if (sourceId == null || code == null) throw invalid("Supply a diagnostic code and reference ID.");
                db.scope(scope.tenantId(), scope.warehouseId(), "console.health.read");
                var matches = db.count("""
                        SELECT count(*) FROM monitoring.operational_finding
                        WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND code=:code AND reference_id=:id
                        """, scope, v("code", code, "id", sourceId));
                if (matches == 0) throw new CatalogNotFound("Operational finding");
                if (matches > 1) throw invalid("The finding reference is ambiguous. Select a specific affected record.");
                yield new Reference(code + ":" + sourceId, "console.health.read", entity, entityId);
            }
        };
    }

    private static void noCode(String code) {
        if (code != null) throw invalid("A diagnostic code applies only to a finding.");
    }

    private static void requireRecord(OpsDatabase db, Scope scope, String table, String permission, Long id) {
        if (id == null) throw invalid("Select a record ID in the current warehouse.");
        db.scope(scope.tenantId(), scope.warehouseId(), permission);
        db.one("SELECT id FROM " + table + " WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id",
                scope, Map.of("id", id), "Affected record");
    }
}
