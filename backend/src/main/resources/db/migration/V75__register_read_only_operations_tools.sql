INSERT INTO ai.tool_definition(code,description,permission_code,risk,timeout_ms,policy,audit_required) VALUES
    ('MAINTENANCE_STATUS','Read scoped scheduled maintenance windows','console.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('OPERATIONS_CONFIGURATION','Read scoped operational setting values and their provenance','administration.config.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('BUSINESS_POLICY_HISTORY','Read history for a registered and authorized policy family','administration.config.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('INSTANCE_OPERATIONS_HEALTH','Read aggregate database and pool health with instance authorization','operations.instance.read','READ_ONLY',2500,'SIGNED_USER_READ',true);
