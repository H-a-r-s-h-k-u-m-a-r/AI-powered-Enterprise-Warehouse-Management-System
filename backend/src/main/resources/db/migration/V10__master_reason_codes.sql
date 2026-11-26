CREATE TABLE master.reason_code (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL REFERENCES tenant.tenant_master(id),
    code varchar(60) NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9._-]{0,59}$'),
    name varchar(160) NOT NULL CHECK (btrim(name) <> ''),
    description varchar(500),
    transaction_type varchar(24) NOT NULL CHECK (transaction_type IN (
        'ADJUSTMENT', 'HOLD', 'CANCELLATION', 'SHORT_PICK', 'RECEIVING_DISCREPANCY', 'OTHER'
    )),
    requires_comment boolean NOT NULL,
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, transaction_type, code),
    UNIQUE (tenant_id, id)
);

INSERT INTO iam.permission_master (code, name, global_only) VALUES
    ('master.reason.read', 'Read transaction reason codes', false),
    ('master.reason.write', 'Maintain transaction reason codes', false);

INSERT INTO iam.role_permission (role_id, permission_id)
SELECT role.id, permission.id FROM iam.role_master role CROSS JOIN iam.permission_master permission
WHERE role.code IN ('PLATFORM_ADMIN', 'TENANT_ADMIN', 'TENANT_AUDITOR')
  AND permission.code IN ('master.reason.read', 'master.reason.write')
  AND (role.code <> 'TENANT_AUDITOR' OR permission.code = 'master.reason.read');

CREATE INDEX audit_master_entity_history_idx ON audit.audit_event (tenant_id, entity_type, entity_id, occurred_at DESC);

GRANT SELECT, INSERT, UPDATE ON master.reason_code TO warehouse_runtime;
GRANT USAGE ON SEQUENCE master.reason_code_id_seq TO warehouse_runtime;
