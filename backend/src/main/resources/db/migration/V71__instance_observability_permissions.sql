INSERT INTO iam.permission_master(code,name,global_only) VALUES
    ('operations.instance.read','Read database and application instance diagnostics',true);

INSERT INTO iam.role_permission(role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE r.code='PLATFORM_ADMIN' AND p.code='operations.instance.read';
