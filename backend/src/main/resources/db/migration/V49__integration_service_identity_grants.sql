GRANT INSERT ON iam.service_account TO warehouse_runtime;
GRANT UPDATE (enabled,updated_at) ON iam.service_account TO warehouse_runtime;

INSERT INTO iam.role_master(code,name,scope,system_role)
VALUES ('INTEGRATION_SOURCE','Integration source','WAREHOUSE',true);
INSERT INTO iam.role_permission(role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE r.code='INTEGRATION_SOURCE' AND p.code='integration.ingest';

ALTER TABLE integration.message_attempt ADD COLUMN business_correlation_id uuid;
GRANT UPDATE (business_correlation_id) ON integration.message_attempt TO warehouse_runtime;
