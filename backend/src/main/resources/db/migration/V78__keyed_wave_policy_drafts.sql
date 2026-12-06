ALTER TABLE config.policy_draft
    ADD COLUMN policy_key varchar(60) NOT NULL DEFAULT '',
    DROP CONSTRAINT policy_draft_family_check,
    ADD CONSTRAINT policy_draft_family_check CHECK (
        (family IN ('SHIPPING', 'OUTBOUND', 'RECEIVING', 'INVENTORY') AND policy_key = '')
        OR (family IN ('ALLOCATION', 'WAVE_RELEASE') AND policy_key ~ '^[A-Z0-9][A-Z0-9_.-]{0,59}$')
    );

CREATE INDEX policy_draft_key_list ON config.policy_draft(tenant_id,warehouse_id,family,policy_key,id DESC)
    WHERE policy_key <> '';

GRANT INSERT (policy_key) ON config.policy_draft TO warehouse_runtime;
