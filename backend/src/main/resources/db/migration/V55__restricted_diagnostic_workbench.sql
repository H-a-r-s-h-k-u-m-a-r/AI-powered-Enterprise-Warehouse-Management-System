CREATE SCHEMA workbench;
CREATE SCHEMA diagnostics;
REVOKE ALL ON SCHEMA workbench,diagnostics FROM PUBLIC;
GRANT USAGE ON SCHEMA workbench TO warehouse_runtime;
DO $bootstrap$
BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname='warehouse_diagnostics') THEN
        RAISE EXCEPTION 'Provision the separate warehouse_diagnostics login before applying V55';
    END IF;
    EXECUTE format('REVOKE TEMPORARY ON DATABASE %I FROM PUBLIC',current_database());
    EXECUTE format('GRANT CONNECT ON DATABASE %I TO warehouse_diagnostics',current_database());
END
$bootstrap$;
GRANT USAGE ON SCHEMA diagnostics TO warehouse_diagnostics;

CREATE TABLE workbench.scope_lease (
    token uuid PRIMARY KEY,
    backend_pid integer NOT NULL CHECK (backend_pid>0),
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    expires_at timestamptz NOT NULL DEFAULT clock_timestamp()+interval '20 seconds',
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);
CREATE INDEX workbench_scope_expiry ON workbench.scope_lease(expires_at);
GRANT SELECT,INSERT,DELETE ON workbench.scope_lease TO warehouse_runtime;

CREATE FUNCTION diagnostics.active_scope()
RETURNS TABLE(tenant_id bigint,warehouse_id bigint)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path=pg_catalog
AS $scope$
    SELECT s.tenant_id,s.warehouse_id FROM workbench.scope_lease s
    WHERE session_user='warehouse_diagnostics' AND s.backend_pid=pg_backend_pid()
      AND s.token::text=current_setting('warehouse_diagnostics.lease',true)
      AND s.expires_at>statement_timestamp()
$scope$;
REVOKE ALL ON FUNCTION diagnostics.active_scope() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION diagnostics.active_scope() TO warehouse_diagnostics;

CREATE TABLE workbench.approved_relation (
    name varchar(63) PRIMARY KEY CHECK (name ~ '^[a-z][a-z0-9_]*$'),
    source_relation varchar(126) NOT NULL,
    permission varchar(80) NOT NULL REFERENCES iam.permission_master(code),
    description varchar(260) NOT NULL
);

CREATE TABLE workbench.diagnostic_template (
    code varchar(48) PRIMARY KEY,
    relation_name varchar(63) NOT NULL REFERENCES workbench.approved_relation(name),
    filter_column varchar(63),
    filter_value varchar(80),
    purpose varchar(220) NOT NULL,
    CHECK ((filter_column IS NULL)=(filter_value IS NULL))
);

CREATE TABLE workbench.schema_snapshot (
    revision char(64) PRIMARY KEY,
    catalog jsonb NOT NULL,
    observed_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE workbench.validation (
    id uuid PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    relation_name varchar(63) NOT NULL REFERENCES workbench.approved_relation(name),
    revision char(64) NOT NULL REFERENCES workbench.schema_snapshot(revision),
    fingerprint char(64) NOT NULL,
    sql_text varchar(4000) NOT NULL,
    parameter_names jsonb NOT NULL,
    correlation_id uuid NOT NULL,
    expires_at timestamptz NOT NULL DEFAULT clock_timestamp()+interval '10 minutes',
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE workbench.query_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    validation_id uuid,
    correlation_id uuid NOT NULL,
    kind varchar(16) NOT NULL CHECK (kind IN ('PROPOSE','VALIDATE','EXECUTE','EXPORT','CANCEL','FEEDBACK')),
    status varchar(48) NOT NULL,
    model varchar(80),
    revision char(64),
    fingerprint char(64),
    duration_ms bigint CHECK (duration_ms>=0),
    row_count int CHECK (row_count BETWEEN 0 AND 50),
    detail varchar(500),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id),
    FOREIGN KEY (tenant_id,warehouse_id,validation_id) REFERENCES workbench.validation(tenant_id,warehouse_id,id)
);
CREATE INDEX workbench_history_owner ON workbench.query_history(tenant_id,warehouse_id,actor_id,id DESC);

CREATE TABLE workbench.saved_query (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    name varchar(80) NOT NULL,
    relation_name varchar(63) NOT NULL REFERENCES workbench.approved_relation(name),
    sql_text varchar(4000) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,actor_id,name),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);
GRANT SELECT ON ALL TABLES IN SCHEMA workbench TO warehouse_runtime;
GRANT INSERT ON workbench.schema_snapshot,workbench.validation,workbench.query_history,workbench.saved_query TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA workbench TO warehouse_runtime;

INSERT INTO iam.permission_master(code,name,global_only) VALUES
    ('ai.sql.read','Browse the scoped SQL workbench',false),
    ('ai.sql.generate','Request a sandbox SQL proposal',false),
    ('ai.sql.execute','Execute validated diagnostic reads',false),
    ('ai.sql.export','Export bounded diagnostic results',false);
INSERT INTO iam.role_permission(role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE p.code IN ('ai.sql.read','ai.sql.generate','ai.sql.execute','ai.sql.export')
  AND r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN','WAREHOUSE_MANAGER')
ON CONFLICT DO NOTHING;

CREATE VIEW diagnostics.facility_locations WITH (security_barrier=true) AS
SELECT x.id, x.code, x.zone_id
FROM facility.location_master x JOIN facility.warehouse_master w ON w.id=x.warehouse_id
JOIN tenant.company_master parent ON parent.id=w.company_id
JOIN diagnostics.active_scope() scope ON scope.tenant_id=parent.tenant_id AND scope.warehouse_id=x.warehouse_id;
COMMENT ON VIEW diagnostics.facility_locations IS 'Facility locations and their zone identifiers';

CREATE VIEW diagnostics.inbound_findings WITH (security_barrier=true) AS
SELECT x.id, x.kind, x.entity_type, x.reference, x.observed_at
FROM inbound.diagnostic_fact x
JOIN diagnostics.active_scope() scope ON scope.tenant_id=x.tenant_id AND scope.warehouse_id=x.warehouse_id;
COMMENT ON VIEW diagnostics.inbound_findings IS 'Deterministic ASN, receiving and putaway findings';

CREATE VIEW diagnostics.inventory_positions WITH (security_barrier=true) AS
SELECT x.id, x.item_code, x.location_code, x.status, x.quantity, x.allocatable_quantity, x.reserved_quantity, x.held_quantity, x.base_uom
FROM inventory.position x
JOIN diagnostics.active_scope() scope ON scope.tenant_id=x.tenant_id AND scope.warehouse_id=x.warehouse_id;
COMMENT ON VIEW diagnostics.inventory_positions IS 'Physical stock, available stock, active reservations and holds in base units';

CREATE VIEW diagnostics.inventory_findings WITH (security_barrier=true) AS
SELECT x.entity_id, x.kind, x.entity_type, x.observed_at, x.correlation_id
FROM inventory.diagnostic_finding x
JOIN diagnostics.active_scope() scope ON scope.tenant_id=x.tenant_id AND scope.warehouse_id=x.warehouse_id;
COMMENT ON VIEW diagnostics.inventory_findings IS 'Inventory integrity, reconciliation and reservation findings';

CREATE VIEW diagnostics.outbound_findings WITH (security_barrier=true) AS
SELECT x.order_id, x.line_id, x.order_code, x.diagnostic_code, x.observed_at, x.correlation_id
FROM outbound.diagnostic_finding x
JOIN diagnostics.active_scope() scope ON scope.tenant_id=x.tenant_id AND scope.warehouse_id=x.warehouse_id;
COMMENT ON VIEW diagnostics.outbound_findings IS 'Outbound order eligibility and commitment findings';

CREATE VIEW diagnostics.wave_findings WITH (security_barrier=true) AS
SELECT x.wave_id, x.plan_id, x.wave_code, x.diagnostic_code, x.observed_at, x.correlation_id
FROM wave.diagnostic_finding x
JOIN diagnostics.active_scope() scope ON scope.tenant_id=x.tenant_id AND scope.warehouse_id=x.warehouse_id;
COMMENT ON VIEW diagnostics.wave_findings IS 'Wave planning, shortages and release integrity findings';

CREATE VIEW diagnostics.wave_progress WITH (security_barrier=true) AS
SELECT x.id, x.code, x.status, x.allocated_quantity, x.picked_quantity, x.packed_quantity, x.staged_quantity, x.shipped_quantity
FROM wave.execution_progress x
JOIN diagnostics.active_scope() scope ON scope.tenant_id=x.tenant_id AND scope.warehouse_id=x.warehouse_id;
COMMENT ON VIEW diagnostics.wave_progress IS 'Wave pick, pack, stage and ship progress in base units';

CREATE VIEW diagnostics.execution_findings WITH (security_barrier=true) AS
SELECT x.wave_id, x.code, x.entity_type, x.reference_id, x.observed_at, x.correlation_id
FROM task.execution_finding x
JOIN diagnostics.active_scope() scope ON scope.tenant_id=x.tenant_id AND scope.warehouse_id=x.warehouse_id;
COMMENT ON VIEW diagnostics.execution_findings IS 'Replenishment, picking and carton consistency findings';

CREATE VIEW diagnostics.shipment_progress WITH (security_barrier=true) AS
SELECT x.id, x.code, x.status, x.staged_quantity, x.loaded_quantity, x.shipped_quantity, x.confirmed_at
FROM shipping.shipment_progress x
JOIN diagnostics.active_scope() scope ON scope.tenant_id=x.tenant_id AND scope.warehouse_id=x.warehouse_id;
COMMENT ON VIEW diagnostics.shipment_progress IS 'Shipment lifecycle and staged, loaded and shipped units';

CREATE VIEW diagnostics.shipping_findings WITH (security_barrier=true) AS
SELECT x.shipment_id, x.load_id, x.code, x.entity_type, x.reference_id, x.observed_at, x.correlation_id
FROM shipping.finding x
JOIN diagnostics.active_scope() scope ON scope.tenant_id=x.tenant_id AND scope.warehouse_id=x.warehouse_id;
COMMENT ON VIEW diagnostics.shipping_findings IS 'Load verification, closure, shipment and dispatch findings';

CREATE VIEW diagnostics.job_executions WITH (security_barrier=true) AS
SELECT x.id, j.code AS job_code, x.status, x.result_code, x.result_count, x.created_at, x.correlation_id
FROM scheduler.job_execution x JOIN scheduler.job_definition j ON (j.tenant_id,j.warehouse_id,j.id)=(x.tenant_id,x.warehouse_id,x.job_id)
JOIN diagnostics.active_scope() scope ON scope.tenant_id=x.tenant_id AND scope.warehouse_id=x.warehouse_id;
COMMENT ON VIEW diagnostics.job_executions IS 'Scheduler executions and result codes without job parameters';

CREATE VIEW diagnostics.integration_messages WITH (security_barrier=true) AS
SELECT x.id, x.status, x.attempt_count, x.error_code, x.created_at, x.correlation_id
FROM integration.message x
JOIN diagnostics.active_scope() scope ON scope.tenant_id=x.tenant_id AND scope.warehouse_id=x.warehouse_id;
COMMENT ON VIEW diagnostics.integration_messages IS 'Integrator message processing status and error codes without payloads';

CREATE VIEW diagnostics.operational_findings WITH (security_barrier=true) AS
SELECT x.code, x.reference_type, x.reference_id, x.severity, x.observed_at, x.correlation_id
FROM monitoring.operational_finding x
JOIN diagnostics.active_scope() scope ON scope.tenant_id=x.tenant_id AND scope.warehouse_id=x.warehouse_id;
COMMENT ON VIEW diagnostics.operational_findings IS 'Console and shipment delivery findings with durable references';

CREATE VIEW diagnostics.outbox_deliveries WITH (security_barrier=true) AS
SELECT x.id, x.event_id, e.event_type, x.status, x.attempt_count, x.confirmed_at, e.correlation_id
FROM event.outbox_delivery x JOIN event.outbox_event e ON (e.tenant_id,e.warehouse_id,e.id)=(x.tenant_id,x.warehouse_id,x.event_id)
JOIN diagnostics.active_scope() scope ON scope.tenant_id=x.tenant_id AND scope.warehouse_id=x.warehouse_id;
COMMENT ON VIEW diagnostics.outbox_deliveries IS 'Published event type, delivery status and acknowledgement timing';

GRANT SELECT ON ALL TABLES IN SCHEMA diagnostics TO warehouse_diagnostics;
INSERT INTO workbench.approved_relation(name,source_relation,permission,description) VALUES
    ('facility_locations','facility.location_master','catalog.read','Facility locations and their zone identifiers'),
    ('inbound_findings','inbound.diagnostic_fact','inbound.read','Deterministic ASN, receiving and putaway findings'),
    ('inventory_positions','inventory.position','inventory.read','Physical stock, available stock, active reservations and holds in base units'),
    ('inventory_findings','inventory.diagnostic_finding','inventory.read','Inventory integrity, reconciliation and reservation findings'),
    ('outbound_findings','outbound.diagnostic_finding','outbound.read','Outbound order eligibility and commitment findings'),
    ('wave_findings','wave.diagnostic_finding','wave.read','Wave planning, shortages and release integrity findings'),
    ('wave_progress','wave.execution_progress','execution.read','Wave pick, pack, stage and ship progress in base units'),
    ('execution_findings','task.execution_finding','execution.read','Replenishment, picking and carton consistency findings'),
    ('shipment_progress','shipping.shipment_progress','shipping.read','Shipment lifecycle and staged, loaded and shipped units'),
    ('shipping_findings','shipping.finding','shipping.diagnostics','Load verification, closure, shipment and dispatch findings'),
    ('job_executions','scheduler.job_execution','console.read','Scheduler executions and result codes without job parameters'),
    ('integration_messages','integration.message','integration.read','Integrator message processing status and error codes without payloads'),
    ('operational_findings','monitoring.operational_finding','console.health.read','Console and shipment delivery findings with durable references'),
    ('outbox_deliveries','event.outbox_delivery','integration.read','Published event type, delivery status and acknowledgement timing');

INSERT INTO workbench.diagnostic_template(code,relation_name,filter_column,filter_value,purpose) VALUES
    ('MISSING_ASN','inbound_findings','kind','MISSING_ASN_RECEIPT','Overdue ASNs with no linked receipt line'),
    ('INCOMPLETE_RECEIVING','inbound_findings','kind','STUCK_RECEIVING','Open or partial receipts and last activity'),
    ('PUTAWAY_BACKLOG','inbound_findings','kind','MISSING_PUTAWAY_TASK','Receiving stock without an active putaway assignment'),
    ('INVENTORY_DISCREPANCY','operational_findings','code','INVENTORY_RECONCILIATION_DISCREPANCY','Unresolved reconciliation differences'),
    ('RESERVATION_INCONSISTENCY','inventory_findings','kind','ORPHANED_RESERVATION','Reservations lacking a valid demand link'),
    ('ORDER_ELIGIBILITY','outbound_findings',NULL,NULL,'Recent outbound validation and eligibility findings'),
    ('WAVE_SHORTAGE','wave_findings','diagnostic_code','ALLOCATION_SHORTAGE','Wave allocation shortages'),
    ('MISSING_PICK_TASK','execution_findings','code','MISSING_PICK_TASK','Allocation evidence with no pick task'),
    ('REPLENISHMENT_DEPENDENCY','execution_findings','code','UNFULFILLED_REPLENISHMENT','Unfulfilled replenishment for dependent pick work'),
    ('PICKING_EXCEPTION','execution_findings',NULL,NULL,'Execution exceptions and reconciliation evidence'),
    ('CARTON_CLOSURE','execution_findings','code','CARTON_CLOSURE_FAILURE','Carton closure consistency findings'),
    ('INCOMPLETE_LOAD_VERIFICATION','shipping_findings',NULL,NULL,'Load, verification and closure findings'),
    ('SHIPMENT_CONFIRMATION','shipping_findings',NULL,NULL,'Shipment confirmations and posting consistency findings'),
    ('UNDELIVERED_SHIPMENT','operational_findings','code','SHIPMENT_NOT_EXTERNALLY_DELIVERED','Confirmed shipments with pending subscribed delivery'),
    ('FAILED_MESSAGE','integration_messages','status','DEAD_LETTER','Inbound messages in the dead-letter queue'),
    ('JOB_NOT_STARTED','job_executions','status','QUEUED','Queued job executions'),
    ('FAILED_JOB','job_executions','status','FAILED','Executions that finished with failed outcome'),
    ('STALE_HOST','operational_findings','code','MISSING_HOST_HEARTBEAT','Hosts beyond expected heartbeat interval'),
    ('OUTBOX_BACKLOG','operational_findings','code','OUTBOX_BACKLOG','Subscriptions with delivery work past threshold');
