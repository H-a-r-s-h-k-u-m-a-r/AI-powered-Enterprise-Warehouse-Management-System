ALTER TABLE packing.carton DROP CONSTRAINT carton_status_check;
ALTER TABLE packing.carton ADD CHECK (status IN ('OPEN','SEALED','STAGED','LOADED','SHIPPED'));
ALTER TABLE task.work_task DROP CONSTRAINT work_task_task_type_check;
ALTER TABLE task.work_task ADD CHECK (task_type IN ('PUTAWAY','PICK','REPLENISH','LOAD'));
ALTER TABLE loading.assignment ADD COLUMN task_id bigint NOT NULL;
ALTER TABLE loading.assignment ADD UNIQUE (tenant_id,warehouse_id,task_id);
ALTER TABLE loading.assignment ADD FOREIGN KEY (tenant_id,warehouse_id,task_id) REFERENCES task.work_task(tenant_id,warehouse_id,id);

CREATE TABLE loading.verification (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    load_id bigint NOT NULL,
    load_version bigint NOT NULL CHECK (load_version>=0),
    policy_revision bigint NOT NULL CHECK (policy_revision>=0),
    digest char(64) NOT NULL,
    passed boolean NOT NULL,
    expected_cartons integer NOT NULL CHECK (expected_cartons>=0),
    loaded_cartons integer NOT NULL CHECK (loaded_cartons>=0),
    expected_quantity numeric(26,6) NOT NULL CHECK (expected_quantity>=0),
    loaded_quantity numeric(26,6) NOT NULL CHECK (loaded_quantity>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,load_id) REFERENCES loading.load_header(tenant_id,warehouse_id,id)
);

CREATE TABLE loading.verification_finding (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    verification_id bigint NOT NULL,
    assignment_id bigint,
    code varchar(40) NOT NULL,
    detail varchar(240) NOT NULL,
    blocking boolean NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,verification_id) REFERENCES loading.verification(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,assignment_id) REFERENCES loading.assignment(tenant_id,warehouse_id,id)
);

CREATE TABLE yard.trailer_seal (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    load_id bigint NOT NULL,
    visit_id bigint NOT NULL,
    code varchar(80) NOT NULL CHECK (btrim(code)<>''),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,code),
    FOREIGN KEY (tenant_id,warehouse_id,load_id) REFERENCES loading.load_header(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,visit_id) REFERENCES yard.trailer_visit(tenant_id,warehouse_id,id)
);

CREATE TABLE loading.closure (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    load_id bigint NOT NULL,
    verification_id bigint NOT NULL,
    load_version bigint NOT NULL,
    seal_id bigint,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,load_id,load_version),
    FOREIGN KEY (tenant_id,warehouse_id,load_id) REFERENCES loading.load_header(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,verification_id) REFERENCES loading.verification(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,seal_id) REFERENCES yard.trailer_seal(tenant_id,warehouse_id,id)
);

CREATE TABLE loading.reopening (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    closure_id bigint NOT NULL,
    reason varchar(500) NOT NULL CHECK (btrim(reason)<>''),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,closure_id),
    FOREIGN KEY (tenant_id,warehouse_id,closure_id) REFERENCES loading.closure(tenant_id,warehouse_id,id)
);

CREATE TABLE shipping.exception (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    load_id bigint,
    shipment_id bigint,
    code varchar(40) NOT NULL,
    description varchar(500) NOT NULL CHECK (btrim(description)<>''),
    status varchar(8) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','RESOLVED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    resolved_at timestamptz,
    resolved_by bigint REFERENCES iam.user_profile(id),
    resolution varchar(500),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    CHECK (load_id IS NOT NULL OR shipment_id IS NOT NULL),
    CHECK ((status='RESOLVED')=(resolved_at IS NOT NULL AND resolved_by IS NOT NULL AND resolution IS NOT NULL)),
    FOREIGN KEY (tenant_id,warehouse_id,load_id) REFERENCES loading.load_header(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,shipment_id) REFERENCES shipping.shipment(tenant_id,warehouse_id,id)
);

CREATE INDEX shipping_open_load_exceptions_idx ON shipping.exception(tenant_id,warehouse_id,load_id) WHERE status='OPEN';
CREATE INDEX load_verification_by_revision_idx ON loading.verification(tenant_id,warehouse_id,load_id,load_version,id DESC);

CREATE VIEW loading.current_closure AS
SELECT c.* FROM loading.closure c
WHERE NOT EXISTS (SELECT 1 FROM loading.reopening r WHERE r.closure_id=c.id);
GRANT SELECT ON loading.current_closure TO warehouse_runtime;
GRANT SELECT,INSERT ON loading.verification,loading.verification_finding,loading.closure,loading.reopening,
    yard.trailer_seal,shipping.exception TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA shipping,loading,yard TO warehouse_runtime;
GRANT UPDATE (status,version,resolved_at,resolved_by,resolution) ON shipping.exception TO warehouse_runtime;
