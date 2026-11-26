GRANT USAGE ON SCHEMA tenant, facility, iam, audit TO warehouse_runtime;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA tenant, facility TO warehouse_runtime;
GRANT SELECT ON ALL TABLES IN SCHEMA iam TO warehouse_runtime;
GRANT INSERT, UPDATE ON iam.user_profile, iam.role_master TO warehouse_runtime;
GRANT INSERT, DELETE ON iam.role_permission, iam.user_role, iam.user_tenant, iam.user_warehouse TO warehouse_runtime;
GRANT SELECT, INSERT ON audit.audit_event, audit.entity_change, audit.security_event TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA tenant, facility, iam, audit TO warehouse_runtime;
