ALTER TABLE putaway.putaway_strategy ADD COLUMN revision bigint;

WITH revisions AS (
    SELECT id, row_number() OVER (PARTITION BY tenant_id, warehouse_id ORDER BY id) AS revision
    FROM putaway.putaway_strategy
)
UPDATE putaway.putaway_strategy s SET revision = r.revision FROM revisions r WHERE r.id = s.id;

ALTER TABLE putaway.putaway_strategy ALTER COLUMN revision SET NOT NULL,
    ADD CHECK (revision > 0), ADD UNIQUE (tenant_id, warehouse_id, revision);
REVOKE UPDATE ON putaway.putaway_strategy FROM warehouse_runtime;
GRANT UPDATE (status, version) ON putaway.putaway_strategy TO warehouse_runtime;

ALTER TABLE config.policy_draft DROP CONSTRAINT policy_draft_family_check,
    ADD CONSTRAINT policy_draft_family_check CHECK (
        (family IN ('SHIPPING', 'OUTBOUND', 'RECEIVING', 'INVENTORY', 'PUTAWAY') AND policy_key = '')
        OR (family IN ('ALLOCATION', 'WAVE_RELEASE') AND policy_key ~ '^[A-Z0-9][A-Z0-9_.-]{0,59}$')
        OR (family IN ('PICKING', 'AUTOMATION') AND policy_key ~ '^[1-9][0-9]{0,18}$')
    );
