ALTER TABLE tenant.tenant_master ADD COLUMN version bigint NOT NULL DEFAULT 0 CHECK (version >= 0);
ALTER TABLE tenant.company_master ADD COLUMN version bigint NOT NULL DEFAULT 0 CHECK (version >= 0);
ALTER TABLE facility.warehouse_master ADD COLUMN version bigint NOT NULL DEFAULT 0 CHECK (version >= 0);
ALTER TABLE facility.warehouse_zone ADD COLUMN version bigint NOT NULL DEFAULT 0 CHECK (version >= 0);
ALTER TABLE facility.location_master ADD COLUMN version bigint NOT NULL DEFAULT 0 CHECK (version >= 0);

CREATE TABLE audit.audit_event (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    action varchar(40) NOT NULL CHECK (action <> ''),
    entity_type varchar(40) NOT NULL CHECK (entity_type <> ''),
    entity_id bigint NOT NULL CHECK (entity_id > 0),
    tenant_id bigint CHECK (tenant_id > 0),
    warehouse_id bigint CHECK (warehouse_id > 0),
    correlation_id uuid NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (warehouse_id IS NULL OR tenant_id IS NOT NULL)
);
CREATE INDEX audit_event_tenant_time_idx ON audit.audit_event (tenant_id, occurred_at DESC, id DESC);
CREATE INDEX audit_event_warehouse_time_idx ON audit.audit_event (warehouse_id, occurred_at DESC, id DESC);
CREATE INDEX audit_event_time_idx ON audit.audit_event (occurred_at DESC, id DESC);
CREATE INDEX audit_event_actor_idx ON audit.audit_event (actor_id);
CREATE INDEX audit_event_correlation_idx ON audit.audit_event (correlation_id);

CREATE TABLE audit.entity_change (
    event_id bigint PRIMARY KEY REFERENCES audit.audit_event(id),
    before_values jsonb,
    after_values jsonb,
    CHECK (before_values IS NOT NULL OR after_values IS NOT NULL),
    CHECK (before_values IS NULL OR jsonb_typeof(before_values) = 'object'),
    CHECK (after_values IS NULL OR jsonb_typeof(after_values) = 'object')
);

CREATE TABLE audit.security_event (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    actor_id bigint REFERENCES iam.user_profile(id),
    action varchar(40) NOT NULL CHECK (action IN ('AUTHENTICATION_REQUIRED', 'ACCESS_DENIED')),
    tenant_id bigint CHECK (tenant_id > 0),
    warehouse_id bigint CHECK (warehouse_id > 0),
    correlation_id uuid NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (warehouse_id IS NULL OR tenant_id IS NOT NULL)
);
CREATE INDEX security_event_time_idx ON audit.security_event (occurred_at DESC, id DESC);
CREATE INDEX security_event_actor_idx ON audit.security_event (actor_id);
CREATE INDEX security_event_correlation_idx ON audit.security_event (correlation_id);
