CREATE TABLE config.setting_target (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code varchar(40) NOT NULL CHECK (code IN ('OPERATIONS_LOG_RETENTION_DAYS','OPERATIONS_RETENTION_PREVIEW')),
    tenant_id bigint REFERENCES tenant.tenant_master(id),
    company_id bigint,
    warehouse_id bigint,
    zone_id bigint,
    process varchar(20) CHECK (process = 'OPERATIONS'),
    CHECK (company_id IS NULL OR tenant_id IS NOT NULL),
    CHECK (warehouse_id IS NULL OR company_id IS NOT NULL),
    CHECK (zone_id IS NULL OR warehouse_id IS NOT NULL),
    CHECK (process IS NULL OR warehouse_id IS NOT NULL),
    FOREIGN KEY (company_id,tenant_id) REFERENCES tenant.company_master(id,tenant_id),
    FOREIGN KEY (warehouse_id,company_id) REFERENCES facility.warehouse_master(id,company_id),
    FOREIGN KEY (warehouse_id,zone_id) REFERENCES facility.warehouse_zone(warehouse_id,id),
    UNIQUE NULLS NOT DISTINCT (code,tenant_id,company_id,warehouse_id,zone_id,process),
    UNIQUE (id,code)
);

CREATE TABLE config.setting_revision (
    target_id bigint NOT NULL,
    code varchar(40) NOT NULL,
    revision bigint NOT NULL CHECK (revision > 0),
    inherit boolean NOT NULL,
    integer_value integer,
    boolean_value boolean,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (target_id,revision),
    FOREIGN KEY (target_id,code) REFERENCES config.setting_target(id,code),
    CHECK ((inherit AND integer_value IS NULL AND boolean_value IS NULL)
        OR (NOT inherit AND (
            (code='OPERATIONS_LOG_RETENTION_DAYS' AND integer_value IS NOT NULL
                AND integer_value BETWEEN 30 AND 3650 AND boolean_value IS NULL)
            OR (code='OPERATIONS_RETENTION_PREVIEW' AND integer_value IS NULL AND boolean_value IS NOT NULL)
        )))
);

COMMENT ON TABLE config.setting_revision IS 'Append-only typed configuration changes. An inherit revision removes the local override.';

INSERT INTO iam.permission_master(code,name,global_only) VALUES
    ('administration.config.read','Review enterprise configuration',false),
    ('administration.config.manage','Publish enterprise configuration revisions',false);

INSERT INTO iam.role_permission(role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE (r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN','WAREHOUSE_MANAGER')
        AND p.code IN ('administration.config.read','administration.config.manage'))
   OR (r.code IN ('WAREHOUSE_VIEWER','TENANT_AUDITOR') AND p.code='administration.config.read')
ON CONFLICT DO NOTHING;

GRANT SELECT,INSERT ON config.setting_target,config.setting_revision TO warehouse_runtime;
GRANT USAGE,SELECT ON SEQUENCE config.setting_target_id_seq TO warehouse_runtime;
