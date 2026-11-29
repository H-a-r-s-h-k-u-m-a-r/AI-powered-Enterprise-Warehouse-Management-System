package com.warehouseos.support;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import static com.warehouseos.inbound.OpsDatabase.v;

@Component
@Profile("local")
class IncidentFacts {
    record Fact(String source, String reference, String permission, String observation, String timeKind,
                OffsetDateTime occurred, UUID sourceCorrelation, UUID validation, Long history, Long document,
                Map<String,Object> values) {
        static Fact missing(String source, String permission, String result) {
            return new Fact(source, null, permission, result, "OBSERVED", null, null, null, null, null, Map.of());
        }
    }

    private final OpsDatabase db;

    IncidentFacts(OpsDatabase db) { this.db = db; }

    @Transactional(readOnly=true, timeout=4)
    public List<Fact> read(Scope scope, SupportSource.Entity entity, long id) {
        db.scope(scope.tenantId(), scope.warehouseId(), entity.permission);
        var args = v("id", id);
        if (entity == SupportSource.Entity.AUTOMATION_FINDING) {
            var rows = new ArrayList<Fact>();
            add(rows, scope, "AUTOMATION_FINDING", entity.permission, "OBSERVED", """
                    SELECT id,code,controller_code,command_id,command_status,command_kind,device_event_id,event_status,
                           acknowledgement_id,attempted_session_id,session_id,connection_status,last_heartbeat_at,
                           heartbeat_seconds,lease_until,created_at,correlation_id
                    FROM automation.diagnostic_evidence
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id
                    """, args);
            return rows.isEmpty() ? List.of(Fact.missing(entity.name(), entity.permission, "NO_MATCH")) : List.copyOf(rows);
        }
        var source = db.optional("SELECT id,status,created_at" + switch (entity) {
            case TASK, ASN, DELIVERY -> "";
            default -> ",correlation_id";
        } + " FROM " + entity.table + " WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id", scope, args);
        if (source == null) return List.of(Fact.missing(entity.name(), entity.permission, "NO_MATCH"));

        var rows = new ArrayList<Fact>();
        rows.add(observed(entity.name(), entity.permission, "CREATED", source));
        switch (entity) {
            case ASN -> add(rows, scope, "ASN_RECEIPT", entity.permission, "CREATED", """
                    SELECT DISTINCT r.id,r.status,r.created_at FROM inbound.receipt_line l JOIN inbound.receipt r
                    ON (r.tenant_id,r.warehouse_id,r.id)=(l.tenant_id,l.warehouse_id,l.receipt_id)
                    WHERE l.tenant_id=:tenant_id AND l.warehouse_id=:warehouse_id AND l.asn_id=:id ORDER BY r.id DESC LIMIT 3
                    """, args);
            case TASK -> add(rows, scope, "TASK_HISTORY", entity.permission, "EXECUTED", """
                    SELECT id,status,previous_status,created_at,correlation_id FROM task.task_status_history
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND task_id=:id ORDER BY id DESC LIMIT 4
                    """, args);
            case RECONCILIATION -> {
                add(rows, scope, "RECONCILIATION_DETAIL", entity.permission, "CREATED", """
                        SELECT id,kind,item_id,wms_quantity,external_quantity,observed_delta,created_at FROM inventory.reconciliation_detail
                        WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND session_id=:id ORDER BY id LIMIT 4
                        """, args);
                add(rows, scope, "LEDGER_LINK", entity.permission, "EXECUTED", """
                        SELECT id,transaction_id,receipt_id,stock_delta,occurred_at,correlation_id FROM inventory.reconciliation_evidence
                        WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND session_id=:id ORDER BY id LIMIT 3
                        """, args);
            }
            case ORDER -> add(rows, scope, "OUTBOUND_HISTORY", entity.permission, "EXECUTED", """
                    SELECT id,status,created_at,correlation_id FROM outbound.order_status_history
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND order_id=:id ORDER BY id DESC LIMIT 4
                    """, args);
            case WAVE -> {
                add(rows, scope, "WAVE_DEMAND", entity.permission, "OBSERVED", """
                        SELECT count(DISTINCT order_id) AS orders,count(DISTINCT line_id) AS lines FROM wave.wave_demand
                        WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND wave_id=:id AND active
                        """, args);
                add(rows, scope, "WAVE_ALLOCATION", entity.permission, "OBSERVED", """
                        SELECT count(*) AS allocations,COALESCE(sum(quantity),0) AS allocated_base_units FROM wave.allocation_result
                        WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND wave_id=:id AND active
                        """, args);
                add(rows, scope, "WAVE_RESERVATION", "inventory.read", "OBSERVED", """
                        SELECT r.id,r.status,r.reserved_quantity,r.remaining_quantity,a.line_id,a.created_at,a.correlation_id FROM wave.allocation_result a
                        JOIN inventory.reservation r ON (r.tenant_id,r.warehouse_id,r.id)=(a.tenant_id,a.warehouse_id,a.reservation_id)
                        WHERE a.tenant_id=:tenant_id AND a.warehouse_id=:warehouse_id AND a.wave_id=:id AND a.active ORDER BY a.id LIMIT 4
                        """, args);
                add(rows, scope, "PICK_REPLENISHMENT_LINK", "execution.read", "OBSERVED", """
                        SELECT r.id,r.pick_task_id,r.task_id,r.status AS request_status,p.status AS pick_status,
                            t.status AS prerequisite_status,r.created_at,r.correlation_id
                        FROM replenishment.request r JOIN task.work_task p
                            ON (p.tenant_id,p.warehouse_id,p.id)=(r.tenant_id,r.warehouse_id,r.pick_task_id)
                        JOIN task.work_task t ON (t.tenant_id,t.warehouse_id,t.id)=(r.tenant_id,r.warehouse_id,r.task_id)
                        JOIN task.execution_dependency d ON (d.tenant_id,d.warehouse_id,d.task_id,d.prerequisite_id)=
                            (r.tenant_id,r.warehouse_id,r.pick_task_id,r.task_id)
                        WHERE r.tenant_id=:tenant_id AND r.warehouse_id=:warehouse_id AND r.wave_id=:id ORDER BY r.id DESC LIMIT 4
                        """, args);
            }
            case LOAD -> add(rows, scope, "CURRENT_LOAD_VERIFICATION", entity.permission, "EXECUTED", """
                    SELECT v.id,v.passed,v.expected_cartons,v.loaded_cartons,v.created_at,v.correlation_id,
                        (SELECT string_agg(DISTINCT f.code,',' ORDER BY f.code) FROM loading.verification_finding f
                         WHERE (f.tenant_id,f.warehouse_id,f.verification_id)=(v.tenant_id,v.warehouse_id,v.id) AND f.blocking) AS blocking_codes
                    FROM loading.verification v JOIN loading.load_header h
                        ON (h.tenant_id,h.warehouse_id,h.id)=(v.tenant_id,v.warehouse_id,v.load_id)
                    WHERE v.tenant_id=:tenant_id AND v.warehouse_id=:warehouse_id AND v.load_id=:id
                    AND (v.load_version=h.version OR v.passed AND h.status IN ('CLOSED','DISPATCHED')
                          AND EXISTS (SELECT 1 FROM loading.current_closure c WHERE c.load_id=h.id AND c.verification_id=v.id))
                    ORDER BY v.id DESC LIMIT 1
                    """, args);
            case SHIPMENT -> {
                add(rows, scope, "SHIPMENT_CONFIRMATION", entity.permission, "EXECUTED", """
                        SELECT id,load_id,created_at,correlation_id FROM shipping.confirmation
                        WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND shipment_id=:id ORDER BY id DESC LIMIT 2
                        """, args);
                add(rows, scope, "SHIPMENT_DELIVERY", "integration.read", "CREATED", """
                        SELECT d.id,d.event_id,d.status,d.attempt_count,d.confirmed_at,e.created_at,e.correlation_id
                        FROM event.outbox_event e JOIN event.outbox_delivery d
                        ON (d.tenant_id,d.warehouse_id,d.event_id)=(e.tenant_id,e.warehouse_id,e.id)
                        WHERE e.tenant_id=:tenant_id AND e.warehouse_id=:warehouse_id AND e.aggregate_type='shipment'
                        AND e.aggregate_id=:id AND e.event_type='shipment.confirmed' ORDER BY d.id DESC LIMIT 4
                        """, args);
            }
            case TRAILER_VISIT -> { /* The typed visit is an authorized reference. Load details require a load ID. */ }
            case JOB_EXECUTION -> {
                add(rows, scope, "JOB_ATTEMPT", entity.permission, "EXECUTED", """
                        SELECT id,attempt_number,status,result_code,host_id,started_at AS occurred_at FROM scheduler.job_attempt
                        WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND execution_id=:id ORDER BY attempt_number DESC LIMIT 4
                        """, args);
                add(rows, scope, "JOB_HOST", entity.permission, "OBSERVED", """
                        SELECT h.id,h.enabled,h.heartbeat_at AS occurred_at,e.scheduled_at,e.available_at,e.status,
                          COALESCE(h.enabled AND h.heartbeat_at>=statement_timestamp()-interval '30 seconds',false) AS host_recent
                        FROM scheduler.job_execution e JOIN scheduler.job_definition j
                          ON (j.tenant_id,j.warehouse_id,j.id)=(e.tenant_id,e.warehouse_id,e.job_id)
                        JOIN scheduler.execution_host h ON (h.tenant_id,h.warehouse_id,h.id)=
                          (e.tenant_id,e.warehouse_id,COALESCE(e.host_id,j.host_id))
                        WHERE e.tenant_id=:tenant_id AND e.warehouse_id=:warehouse_id AND e.id=:id
                        """, args);
            }
            case INTEGRATION_MESSAGE -> add(rows, scope, "MESSAGE_ATTEMPT", entity.permission, "EXECUTED", """
                    SELECT id,attempt_number,status,error_code,started_at AS occurred_at,correlation_id
                    FROM integration.message_attempt WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND message_id=:id
                    ORDER BY attempt_number DESC LIMIT 4
                    """, args);
            case DELIVERY -> {
                add(rows, scope, "DELIVERY_ATTEMPT", entity.permission, "EXECUTED", """
                        SELECT id,attempt_number,status,http_status,error_code,started_at AS occurred_at,correlation_id
                        FROM event.delivery_attempt WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND delivery_id=:id
                        ORDER BY attempt_number DESC LIMIT 4
                        """, args);
                add(rows, scope, "DELIVERY_ACKNOWLEDGEMENT", entity.permission, "ACKNOWLEDGED", """
                        SELECT a.id,t.id AS attempt_id,a.acknowledged_at AS occurred_at,t.correlation_id
                        FROM event.delivery_attempt t JOIN event.delivery_acknowledgement a
                          ON (a.tenant_id,a.warehouse_id,a.attempt_id)=(t.tenant_id,t.warehouse_id,t.id)
                        WHERE t.tenant_id=:tenant_id AND t.warehouse_id=:warehouse_id AND t.delivery_id=:id ORDER BY a.id DESC LIMIT 3
                        """, args);
            }
        }
        if (source.get("correlation_id") instanceof UUID correlation) {
            var linked = v("correlation", correlation);
            add(rows, scope, "STRUCTURED_LOG", "console.read", "CREATED", """
                    SELECT id,severity,code,measured_count,created_at,correlation_id FROM monitoring.operational_log
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND correlation_id=:correlation ORDER BY id DESC LIMIT 2
                    """, linked);
            add(rows, scope, "AUDIT_EVENT", "audit.read", "EXECUTED", """
                    SELECT id,action,entity_type,entity_id,occurred_at,correlation_id FROM audit.audit_event
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND correlation_id=:correlation ORDER BY id DESC LIMIT 2
                    """, linked);
        }
        return List.copyOf(rows);
    }

    private void add(List<Fact> rows, Scope scope, String code, String permission, String timeKind, String query, Map<String,Object> args) {
        if (!db.can(scope, permission)) return;
        db.rows(query, scope, args).forEach(row -> rows.add(observed(code, permission, timeKind, row)));
    }

    static Fact observed(String source, String permission, String timeKind, Map<String,Object> row) {
        var recorded = row.getOrDefault("occurred_at", row.getOrDefault("observed_at", row.get("created_at")));
        var correlation = row.get("correlation_id");
        var reference = row.getOrDefault("id", row.getOrDefault("reference_id", row.get("entity_id")));
        return new Fact(source, reference == null ? null : reference.toString(), permission, "OBSERVED", timeKind,
                time(recorded), correlation == null ? null : UUID.fromString(correlation.toString()), null, null, null,
                OpsDatabase.present(row));
    }

    static OffsetDateTime time(Object value) {
        if (value instanceof java.sql.Timestamp timestamp) return timestamp.toInstant().atOffset(ZoneOffset.UTC);
        if (value instanceof OffsetDateTime date) return date.withOffsetSameInstant(ZoneOffset.UTC);
        if (value == null) return null;
        String iso = value.toString().replace(' ', 'T');
        try { return OffsetDateTime.parse(iso).withOffsetSameInstant(ZoneOffset.UTC); }
        catch (java.time.format.DateTimeParseException ignored) {
            try { return Instant.parse(iso.replaceFirst("([+-]\\d{2})$", "$1:00")).atOffset(ZoneOffset.UTC); }
            catch (java.time.format.DateTimeParseException invalid) { return null; }
        }
    }
}
