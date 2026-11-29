INSERT INTO ai.tool_definition(code,description,permission_code,risk,timeout_ms,policy,audit_required) VALUES
    ('RECOVERY_STATUS','Read approved recovery status and verification in the selected warehouse','recovery.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('RECOVERY_REQUIREMENTS','Read recovery risk and approval rules in the selected warehouse','recovery.read','READ_ONLY',2500,'SIGNED_USER_READ',true);
