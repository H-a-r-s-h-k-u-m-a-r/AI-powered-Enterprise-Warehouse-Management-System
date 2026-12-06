CREATE TABLE config.policy_draft (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    family varchar(16) NOT NULL CHECK (family IN ('SHIPPING', 'OUTBOUND')),
    base_revision bigint NOT NULL CHECK (base_revision >= 0),
    payload jsonb NOT NULL CHECK (jsonb_typeof(payload) = 'object' AND octet_length(payload::text) <= 8192),
    status varchar(16) NOT NULL DEFAULT 'DRAFT'
        CHECK (status IN ('DRAFT','VALIDATED','ACTIVATED','RETIRED')),
    installed_revision bigint,
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_by bigint NOT NULL REFERENCES iam.user_profile(id),
    creation_correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id),
    CHECK (
        (status = 'ACTIVATED' AND installed_revision IS NOT NULL AND installed_revision = base_revision + 1)
        OR (status <> 'ACTIVATED' AND installed_revision IS NULL)
    )
);

CREATE INDEX policy_draft_scope_list ON config.policy_draft(tenant_id,warehouse_id,family,id DESC);

CREATE FUNCTION config.check_policy_draft_transition() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.version <> OLD.version + 1 OR NOT (
        (OLD.status = 'DRAFT' AND NEW.status IN ('VALIDATED','RETIRED'))
        OR (OLD.status = 'VALIDATED' AND NEW.status IN ('ACTIVATED','RETIRED'))
    ) THEN
        RAISE EXCEPTION 'Invalid policy draft transition' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER policy_draft_transition BEFORE UPDATE ON config.policy_draft
    FOR EACH ROW EXECUTE FUNCTION config.check_policy_draft_transition();

GRANT SELECT ON config.policy_draft TO warehouse_runtime;
GRANT INSERT (tenant_id, warehouse_id, family, base_revision, payload, created_by, creation_correlation_id)
    ON config.policy_draft TO warehouse_runtime;
GRANT UPDATE (status, installed_revision, version, updated_at) ON config.policy_draft TO warehouse_runtime;
GRANT USAGE, SELECT ON SEQUENCE config.policy_draft_id_seq TO warehouse_runtime;
