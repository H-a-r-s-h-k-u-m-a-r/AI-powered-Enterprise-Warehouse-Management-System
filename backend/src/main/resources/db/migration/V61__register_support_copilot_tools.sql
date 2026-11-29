INSERT INTO ai.tool_definition(code,description,permission_code,risk,timeout_ms,policy,audit_required) VALUES
    ('SUPPORT_INCIDENTS','Search or view scoped incidents','support.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('SUPPORT_FINDINGS','Read scoped, currently authorized investigation findings','support.evidence','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('SUPPORT_RUNBOOKS','Find published scoped support runbooks','support.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('SUPPORT_KNOWN_ERRORS','Find published scoped known errors','support.read','READ_ONLY',2500,'SIGNED_USER_READ',true);
