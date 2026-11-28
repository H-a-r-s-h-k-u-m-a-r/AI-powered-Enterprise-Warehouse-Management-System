CREATE TABLE workbench.approved_schema (
    name varchar(63) PRIMARY KEY,
    description varchar(260) NOT NULL
);
INSERT INTO workbench.approved_schema VALUES ('diagnostics','Warehouse scoped projections for the SQL Workbench');

CREATE TABLE workbench.relationship (
    left_relation varchar(63) NOT NULL REFERENCES workbench.approved_relation(name),
    right_relation varchar(63) NOT NULL REFERENCES workbench.approved_relation(name),
    left_column varchar(63) NOT NULL,
    right_column varchar(63) NOT NULL,
    predicate varchar(260) NOT NULL,
    PRIMARY KEY (left_relation,right_relation,left_column,right_column)
);
INSERT INTO workbench.relationship VALUES
    ('wave_progress','wave_findings','id','wave_id','Both records must belong to the same tenant and warehouse.'),
    ('wave_progress','execution_findings','id','wave_id','Both records must belong to the same tenant and warehouse.'),
    ('shipment_progress','shipping_findings','id','shipment_id','Both records must belong to the same tenant and warehouse.'),
    ('job_executions','operational_findings','id','reference_id','Use reference_type = execution in the same tenant and warehouse.'),
    ('integration_messages','operational_findings','id','reference_id','Use reference_type = message in the same tenant and warehouse.');

CREATE TABLE workbench.business_term (
    term varchar(60) PRIMARY KEY,
    definition varchar(260) NOT NULL
);
INSERT INTO workbench.business_term VALUES
    ('Tenant','The owner of the warehouse company. Database scope uses the tenant and warehouse together.'),
    ('Physical on-hand','Quantity tracked at a physical stock position in base units.'),
    ('Available units','Eligible on-hand after reservations and applicable inventory holds.'),
    ('Reservation','Units already committed to an active warehouse demand.'),
    ('Picked units','Net quantity confirmed by pick operations.'),
    ('Packed units','Net quantity confirmed inside cartons.'),
    ('Shipped units','Quantity backed by a shipment confirmation and the inventory ledger.'),
    ('Correlation ID','A shared reference to evidence from the same warehouse operation.'),
    ('Index validity','PostgreSQL readiness and validity flags. Physical consistency requires separate evidence.');

CREATE TABLE workbench.status_definition (
    relation_name varchar(63) NOT NULL REFERENCES workbench.approved_relation(name),
    status varchar(50) NOT NULL,
    meaning varchar(200) NOT NULL,
    PRIMARY KEY (relation_name,status)
);
INSERT INTO workbench.status_definition VALUES
    ('job_executions','QUEUED','Execution is waiting for a worker or a scheduling restriction to clear.'),
    ('job_executions','RUNNING','A worker has claimed execution.'),
    ('job_executions','FAILED','Execution finished with a failed outcome.'),
    ('job_executions','SUCCEEDED','Execution finished successfully.'),
    ('integration_messages','DEAD_LETTER','Processing exhausted its retry path or encountered a permanent rejection.'),
    ('integration_messages','PROCESSED','The integration handler processed the message.'),
    ('shipment_progress','PLANNED','Shipment is being prepared for loading and confirmation.'),
    ('shipment_progress','CONFIRMED','Shipment posting was confirmed and has inventory evidence.'),
    ('inventory_positions','AVAILABLE','The inventory status permits availability subject to holds, commitments and policy.'),
    ('outbox_deliveries','ACKNOWLEDGED','The configured receiver acknowledged the durable event.');

CREATE VIEW diagnostics.master_items WITH (security_barrier=true) AS
SELECT a.id,i.code AS item_code,i.base_uom,a.pick_mode,a.replenishment_enabled,a.status
FROM master.item_warehouse a JOIN master.item_master i ON (i.tenant_id,i.id)=(a.tenant_id,a.item_id)
JOIN diagnostics.active_scope() scope ON (scope.tenant_id,scope.warehouse_id)=(a.tenant_id,a.warehouse_id);

CREATE VIEW diagnostics.knowledge_publications WITH (security_barrier=true) AS
SELECT d.id,d.code,d.version,d.active
FROM knowledge.document d JOIN diagnostics.active_scope() scope
    ON (scope.tenant_id,scope.warehouse_id)=(d.tenant_id,d.warehouse_id)
WHERE d.visibility='WAREHOUSE' AND d.active;

CREATE VIEW diagnostics.index_validity WITH (security_barrier=true) AS
SELECT p.name AS relation_name,idx.relname AS index_name,i.indisvalid AS valid,i.indisready AS ready
FROM diagnostics.active_scope() scope CROSS JOIN workbench.approved_relation p
JOIN pg_catalog.pg_namespace n ON n.nspname=split_part(p.source_relation,'.',1) AND n.nspname<>'pg_catalog'
JOIN pg_catalog.pg_class base ON base.relnamespace=n.oid AND base.relname=split_part(p.source_relation,'.',2)
JOIN pg_catalog.pg_index i ON i.indrelid=base.oid
JOIN pg_catalog.pg_class idx ON idx.oid=i.indexrelid;

INSERT INTO workbench.approved_relation(name,source_relation,permission,description) VALUES
    ('master_items','master.item_warehouse','master.warehouse.read','Item assignments, pick mode and replenishment settings'),
    ('knowledge_publications','knowledge.document','ai.knowledge.read','Active warehouse-visible document codes and revision counters'),
    ('index_validity','pg_catalog.pg_index','console.health.read','PostgreSQL catalog flags for registered business source indexes');
INSERT INTO workbench.diagnostic_template(code,relation_name,filter_column,filter_value,purpose) VALUES
    ('INDEX_VALIDITY','index_validity',NULL,NULL,'Inspect catalog index flags for registered diagnostic sources');
GRANT SELECT ON workbench.approved_schema,workbench.relationship,workbench.business_term,workbench.status_definition TO warehouse_runtime;
GRANT SELECT ON diagnostics.master_items,diagnostics.knowledge_publications,diagnostics.index_validity TO warehouse_diagnostics;

ALTER TABLE workbench.query_history ADD COLUMN prompt_version varchar(60);
CREATE FUNCTION workbench.purge_expired(p_tenant bigint,p_warehouse bigint)
RETURNS void LANGUAGE sql SECURITY DEFINER SET search_path=pg_catalog
AS $retention$
    DELETE FROM workbench.query_history h WHERE h.tenant_id=p_tenant AND h.warehouse_id=p_warehouse
       AND h.created_at<statement_timestamp()-interval '30 days';
    DELETE FROM workbench.validation v WHERE v.tenant_id=p_tenant AND v.warehouse_id=p_warehouse
       AND v.expires_at<statement_timestamp()-interval '30 days'
       AND NOT EXISTS (SELECT FROM workbench.query_history h WHERE h.validation_id=v.id);
$retention$;
REVOKE ALL ON FUNCTION workbench.purge_expired(bigint,bigint) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION workbench.purge_expired(bigint,bigint) TO warehouse_runtime;

INSERT INTO ai.tool_definition(code,description,permission_code,risk,timeout_ms,policy,audit_required) VALUES
    ('WORKBENCH_METADATA','Find approved diagnostic metadata','ai.sql.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('WORKBENCH_TEMPLATES','Find approved diagnostic template summaries','ai.sql.read','READ_ONLY',2500,'SIGNED_USER_READ',true);
