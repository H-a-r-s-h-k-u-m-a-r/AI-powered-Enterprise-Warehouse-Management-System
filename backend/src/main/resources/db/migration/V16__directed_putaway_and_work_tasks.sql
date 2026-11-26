CREATE SCHEMA putaway;
CREATE SCHEMA task;

CREATE TABLE putaway.putaway_strategy (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    code varchar(40) NOT NULL,
    ordering varchar(16) NOT NULL CHECK (ordering IN ('PRIORITY','CONSOLIDATE')),
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE','INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, code),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id)
);

CREATE TABLE putaway.putaway_rule (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    strategy_id bigint NOT NULL,
    zone_id bigint NOT NULL,
    priority integer NOT NULL CHECK (priority BETWEEN 1 AND 999),
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE','INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, strategy_id, zone_id),
    FOREIGN KEY (tenant_id, warehouse_id, strategy_id) REFERENCES putaway.putaway_strategy(tenant_id, warehouse_id, id),
    FOREIGN KEY (warehouse_id, zone_id) REFERENCES facility.warehouse_zone(warehouse_id, id)
);

CREATE TABLE putaway.putaway_request (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    balance_id bigint NOT NULL,
    policy_id bigint NOT NULL,
    strategy_id bigint,
    status varchar(12) NOT NULL CHECK (status IN ('OPEN','ASSIGNED','NO_LOCATION','COMPLETED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, balance_id),
    FOREIGN KEY (tenant_id, warehouse_id, policy_id)
        REFERENCES config.receiving_policy(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, strategy_id) REFERENCES putaway.putaway_strategy(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id)
);

CREATE TABLE putaway.putaway_candidate (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    request_id bigint NOT NULL,
    attempt bigint NOT NULL CHECK (attempt >= 0),
    location_id bigint NOT NULL,
    eligible boolean NOT NULL,
    reason varchar(100),
    priority integer NOT NULL CHECK (priority BETWEEN 1 AND 999),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, request_id, attempt, location_id),
    CHECK (eligible = (reason IS NULL)),
    FOREIGN KEY (tenant_id, warehouse_id, request_id) REFERENCES putaway.putaway_request(tenant_id, warehouse_id, id),
    FOREIGN KEY (warehouse_id, location_id) REFERENCES facility.location_master(warehouse_id, id)
);

CREATE TABLE task.work_task (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    task_type varchar(12) NOT NULL CHECK (task_type = 'PUTAWAY'),
    status varchar(12) NOT NULL CHECK (status IN ('ASSIGNED','IN_PROGRESS','COMPLETED','CANCELLED','EXCEPTION')),
    assigned_actor_id bigint REFERENCES iam.user_profile(id),
    priority integer NOT NULL CHECK (priority BETWEEN 1 AND 999),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id)
);

CREATE TABLE task.task_status_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    task_id bigint NOT NULL,
    status varchar(12) NOT NULL CHECK (status IN ('ASSIGNED','IN_PROGRESS','COMPLETED','CANCELLED','EXCEPTION')),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, warehouse_id, task_id) REFERENCES task.work_task(tenant_id, warehouse_id, id)
);

CREATE TABLE putaway.putaway_assignment (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    request_id bigint NOT NULL,
    task_id bigint NOT NULL,
    balance_id bigint NOT NULL,
    source_location_id bigint NOT NULL,
    destination_location_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity > 0),
    reserved_weight_g numeric(30,6) CHECK (reserved_weight_g > 0),
    reserved_volume_mm3 numeric(38,6) CHECK (reserved_volume_mm3 > 0),
    active boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, task_id),
    CHECK (source_location_id <> destination_location_id),
    FOREIGN KEY (tenant_id, warehouse_id, request_id) REFERENCES putaway.putaway_request(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, task_id) REFERENCES task.work_task(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id),
    FOREIGN KEY (warehouse_id, source_location_id) REFERENCES facility.location_master(warehouse_id, id),
    FOREIGN KEY (warehouse_id, destination_location_id) REFERENCES facility.location_master(warehouse_id, id)
);

CREATE TABLE putaway.putaway_confirmation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    assignment_id bigint NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, assignment_id),
    FOREIGN KEY (tenant_id, warehouse_id, assignment_id) REFERENCES putaway.putaway_assignment(tenant_id, warehouse_id, id)
);

CREATE TABLE putaway.putaway_exception (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    request_id bigint NOT NULL,
    task_id bigint,
    kind varchar(16) NOT NULL CHECK (kind IN ('NO_LOCATION','TASK_EXCEPTION')),
    detail varchar(500) NOT NULL CHECK (btrim(detail) <> ''),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, warehouse_id, request_id) REFERENCES putaway.putaway_request(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, task_id) REFERENCES task.work_task(tenant_id, warehouse_id, id)
);

CREATE UNIQUE INDEX putaway_active_strategy_idx ON putaway.putaway_strategy (tenant_id, warehouse_id) WHERE status = 'ACTIVE';
CREATE UNIQUE INDEX putaway_active_balance_idx ON putaway.putaway_assignment (tenant_id, warehouse_id, balance_id) WHERE active;
CREATE INDEX putaway_reservation_location_idx ON putaway.putaway_assignment
    (tenant_id, warehouse_id, destination_location_id) WHERE active;
GRANT USAGE ON SCHEMA putaway TO warehouse_runtime;
GRANT SELECT, INSERT ON ALL TABLES IN SCHEMA putaway TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA putaway TO warehouse_runtime;
GRANT UPDATE ON putaway.putaway_strategy, putaway.putaway_rule, putaway.putaway_request TO warehouse_runtime;
GRANT USAGE ON SCHEMA task TO warehouse_runtime;
GRANT SELECT, INSERT ON ALL TABLES IN SCHEMA task TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA task TO warehouse_runtime;
GRANT UPDATE ON task.work_task TO warehouse_runtime;
GRANT UPDATE (active) ON putaway.putaway_assignment TO warehouse_runtime;
