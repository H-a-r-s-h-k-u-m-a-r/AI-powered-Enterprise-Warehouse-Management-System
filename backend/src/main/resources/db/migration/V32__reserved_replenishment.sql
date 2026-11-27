CREATE SCHEMA replenishment;
ALTER TABLE task.execution_dependency ADD COLUMN cancelled_at timestamptz;
GRANT UPDATE (cancelled_at) ON task.execution_dependency TO warehouse_runtime;
ALTER TABLE inventory.reservation_history DROP CONSTRAINT reservation_history_action_check;
ALTER TABLE inventory.reservation_history ADD CHECK (action IN ('RESERVE','CONSUME','CANCEL','RELEASE','EXPIRE','RELOCATE'));

CREATE TABLE replenishment.request (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    allocation_id bigint NOT NULL,
    reservation_id bigint NOT NULL,
    pick_task_id bigint NOT NULL,
    task_id bigint NOT NULL,
    source_balance_id bigint NOT NULL,
    source_location_id bigint NOT NULL,
    destination_location_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    reserved_weight_g numeric(30,6) CHECK (reserved_weight_g>0),
    reserved_volume_mm3 numeric(38,6) CHECK (reserved_volume_mm3>0),
    status varchar(12) NOT NULL DEFAULT 'PLANNED' CHECK (status IN ('PLANNED','COMPLETED','CANCELLED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,task_id),
    CHECK (source_location_id<>destination_location_id AND pick_task_id<>task_id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,allocation_id) REFERENCES wave.allocation_result(tenant_id,warehouse_id,wave_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,reservation_id) REFERENCES inventory.reservation(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,pick_task_id) REFERENCES task.work_task(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,task_id) REFERENCES task.work_task(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,source_balance_id) REFERENCES inventory.inventory_balance(tenant_id,warehouse_id,id),
    FOREIGN KEY (warehouse_id,source_location_id) REFERENCES facility.location_master(warehouse_id,id),
    FOREIGN KEY (warehouse_id,destination_location_id) REFERENCES facility.location_master(warehouse_id,id)
);
CREATE UNIQUE INDEX active_replenishment_pick_idx ON replenishment.request(tenant_id,warehouse_id,pick_task_id) WHERE status='PLANNED';
CREATE INDEX replenishment_capacity_idx ON replenishment.request(tenant_id,warehouse_id,destination_location_id) WHERE status='PLANNED';

CREATE TABLE replenishment.confirmation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    request_id bigint NOT NULL,
    destination_balance_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,request_id),
    FOREIGN KEY (tenant_id,warehouse_id,request_id) REFERENCES replenishment.request(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,destination_balance_id) REFERENCES inventory.inventory_balance(tenant_id,warehouse_id,id)
);

GRANT USAGE ON SCHEMA replenishment TO warehouse_runtime;
GRANT SELECT,INSERT ON ALL TABLES IN SCHEMA replenishment TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA replenishment TO warehouse_runtime;
GRANT UPDATE (status,version) ON replenishment.request TO warehouse_runtime;
