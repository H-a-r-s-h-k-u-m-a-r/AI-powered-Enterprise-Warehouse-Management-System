CREATE SCHEMA wave;

CREATE TABLE wave.allocation_strategy (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    code varchar(60) NOT NULL CHECK (btrim(code)<>''),
    revision bigint NOT NULL CHECK (revision>0),
    ordering varchar(8) NOT NULL CHECK (ordering IN ('FIFO','FEFO','LOCATION')),
    packaging varchar(8) NOT NULL CHECK (packaging IN ('EACH','CASE','PALLET','MIXED')),
    prefer_pick_face boolean NOT NULL,
    consolidate boolean NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,code,revision),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE wave.allocation_rule (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    strategy_id bigint NOT NULL,
    zone_id bigint NOT NULL,
    allowed boolean NOT NULL,
    priority int NOT NULL CHECK (priority BETWEEN 1 AND 999),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,strategy_id,zone_id),
    FOREIGN KEY (tenant_id,warehouse_id,strategy_id) REFERENCES wave.allocation_strategy(tenant_id,warehouse_id,id),
    FOREIGN KEY (warehouse_id,zone_id) REFERENCES facility.warehouse_zone(warehouse_id,id)
);

CREATE TABLE wave.release_policy (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    code varchar(60) NOT NULL CHECK (btrim(code)<>''),
    revision bigint NOT NULL CHECK (revision>0),
    allow_partial boolean NOT NULL,
    shortage_action varchar(10) NOT NULL CHECK (shortage_action IN ('BLOCK','LEAVE_OPEN','BACKORDER')),
    require_pick_face boolean NOT NULL,
    reservation_minutes int NOT NULL CHECK (reservation_minutes BETWEEN 5 AND 10080),
    allow_released_cancel boolean NOT NULL,
    backorder_reason_id bigint,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,code,revision),
    CHECK ((shortage_action='BACKORDER')=(backorder_reason_id IS NOT NULL)),
    CHECK (allow_partial OR shortage_action='BLOCK'),
    FOREIGN KEY (tenant_id,backorder_reason_id) REFERENCES master.reason_code(tenant_id,id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE wave.pick_location (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    location_id bigint NOT NULL,
    pick_face boolean NOT NULL,
    strategy_priority int NOT NULL CHECK (strategy_priority BETWEEN 1 AND 999),
    revision bigint NOT NULL CHECK (revision>0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,location_id,revision),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id),
    FOREIGN KEY (warehouse_id,location_id) REFERENCES facility.location_master(warehouse_id,id)
);

CREATE TABLE wave.wave_template (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    code varchar(60) NOT NULL CHECK (btrim(code)<>''),
    revision bigint NOT NULL CHECK (revision>0),
    strategy_id bigint NOT NULL,
    policy_id bigint NOT NULL,
    max_orders int NOT NULL CHECK (max_orders BETWEEN 1 AND 100),
    max_lines int NOT NULL CHECK (max_lines BETWEEN 1 AND 250),
    max_units numeric(24,6) CHECK (max_units>0),
    max_weight_g numeric(38,6) CHECK (max_weight_g>0),
    max_volume_mm3 numeric(38,6) CHECK (max_volume_mm3>0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,code,revision),
    FOREIGN KEY (tenant_id,warehouse_id,strategy_id) REFERENCES wave.allocation_strategy(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,policy_id) REFERENCES wave.release_policy(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE wave.wave_selection_rule (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    template_id bigint NOT NULL,
    order_type varchar(24) REFERENCES outbound.order_type(code),
    route_code varchar(60),
    event_code varchar(60),
    destination_code varchar(60),
    priority varchar(16) REFERENCES outbound.order_priority(code),
    requested_ship_date date,
    late_ship_date date,
    start_days int NOT NULL CHECK (start_days BETWEEN -365 AND 365),
    end_days int NOT NULL CHECK (end_days BETWEEN -365 AND 365),
    CHECK (end_days>=start_days),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,template_id),
    FOREIGN KEY (tenant_id,warehouse_id,template_id) REFERENCES wave.wave_template(tenant_id,warehouse_id,id)
);

CREATE TABLE wave.wave_header (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    code varchar(80) NOT NULL CHECK (btrim(code)<>''),
    template_id bigint,
    strategy_id bigint NOT NULL,
    policy_id bigint NOT NULL,
    active_plan_id bigint,
    status varchar(16) NOT NULL CHECK (status IN ('DRAFT','PLANNING','PLANNED','PLAN_FAILED','HELD','RELEASING','RELEASED',
       'RELEASE_FAILED','CANCELLING','CANCELLED')),
    hold_from varchar(16) CHECK (hold_from IN ('DRAFT','PLANNED','PLAN_FAILED','RELEASE_FAILED')),
    CHECK ((status='HELD')=(hold_from IS NOT NULL)),
    notes varchar(500),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,code),
    FOREIGN KEY (tenant_id,warehouse_id,template_id) REFERENCES wave.wave_template(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,strategy_id) REFERENCES wave.allocation_strategy(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,policy_id) REFERENCES wave.release_policy(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE wave.wave_order (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    order_id bigint NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,wave_id,order_id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id) REFERENCES wave.wave_header(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,order_id) REFERENCES outbound.outbound_order(tenant_id,warehouse_id,id)
);

CREATE TABLE wave.wave_demand (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    order_id bigint NOT NULL,
    line_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    active boolean NOT NULL DEFAULT true,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,wave_id,id),
    UNIQUE (tenant_id,warehouse_id,wave_id,line_id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,order_id) REFERENCES wave.wave_order(tenant_id,warehouse_id,wave_id,order_id),
    FOREIGN KEY (tenant_id,warehouse_id,order_id,line_id) REFERENCES outbound.outbound_order_line(tenant_id,warehouse_id,order_id,id)
);

CREATE TABLE wave.wave_plan (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    plan_version bigint NOT NULL CHECK (plan_version>0),
    strategy_id bigint NOT NULL,
    policy_id bigint NOT NULL,
    template_id bigint,
    outbound_policy_revision bigint NOT NULL CHECK (outbound_policy_revision>=0),
    planning_date date NOT NULL,
    plan_digest char(64) NOT NULL,
    status varchar(10) NOT NULL CHECK (status IN ('READY','SHORT','FAILED')),
    planned_quantity numeric(24,6) NOT NULL CHECK (planned_quantity>=0),
    shortage_quantity numeric(24,6) NOT NULL CHECK (shortage_quantity>=0),
    weight_g numeric(38,6),
    volume_mm3 numeric(38,6),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,wave_id,id),
    UNIQUE (tenant_id,warehouse_id,wave_id,plan_version),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id) REFERENCES wave.wave_header(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,strategy_id) REFERENCES wave.allocation_strategy(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,policy_id) REFERENCES wave.release_policy(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,template_id) REFERENCES wave.wave_template(tenant_id,warehouse_id,id)
);

ALTER TABLE wave.wave_header ADD FOREIGN KEY (tenant_id,warehouse_id,id,active_plan_id)
    REFERENCES wave.wave_plan(tenant_id,warehouse_id,wave_id,id);

CREATE TABLE wave.plan_detail (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    plan_id bigint NOT NULL,
    demand_id bigint NOT NULL,
    order_id bigint NOT NULL,
    line_id bigint NOT NULL,
    item_id bigint NOT NULL,
    base_uom varchar(16) NOT NULL,
    order_version bigint NOT NULL,
    line_version bigint NOT NULL,
    fulfillment_version bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    planned_quantity numeric(24,6) NOT NULL CHECK (planned_quantity>=0 AND planned_quantity<=quantity),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,wave_id,plan_id,id),
    UNIQUE (tenant_id,warehouse_id,wave_id,plan_id,demand_id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,plan_id) REFERENCES wave.wave_plan(tenant_id,warehouse_id,wave_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,demand_id) REFERENCES wave.wave_demand(tenant_id,warehouse_id,wave_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,order_id,line_id) REFERENCES outbound.outbound_order_line(tenant_id,warehouse_id,order_id,id),
    FOREIGN KEY (tenant_id,item_id) REFERENCES master.item_master(tenant_id,id)
);

CREATE TABLE wave.allocation_request (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    plan_id bigint NOT NULL,
    detail_id bigint NOT NULL,
    requested_quantity numeric(24,6) NOT NULL CHECK (requested_quantity>0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,wave_id,plan_id,id),
    UNIQUE (tenant_id,warehouse_id,plan_id,detail_id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,plan_id,detail_id) REFERENCES wave.plan_detail(tenant_id,warehouse_id,wave_id,plan_id,id)
);

CREATE TABLE wave.allocation_candidate (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    plan_id bigint NOT NULL,
    request_id bigint NOT NULL,
    balance_id bigint NOT NULL,
    balance_version bigint NOT NULL,
    location_id bigint NOT NULL,
    lpn_id bigint NOT NULL,
    lot_id bigint,
    rank int NOT NULL CHECK (rank>0),
    observed_available numeric(24,6) NOT NULL CHECK (observed_available>=0),
    selected_quantity numeric(24,6) NOT NULL CHECK (selected_quantity BETWEEN 0 AND observed_available),
    picking_method varchar(8) CHECK (picking_method IN ('EACH','CASE','PALLET')),
    decision_code varchar(40) NOT NULL,
    CHECK ((selected_quantity>0)=(decision_code='SELECTED' AND picking_method IS NOT NULL)),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,wave_id,plan_id,id),
    UNIQUE (tenant_id,warehouse_id,request_id,balance_id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,plan_id,request_id) REFERENCES wave.allocation_request(tenant_id,warehouse_id,wave_id,plan_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,balance_id) REFERENCES inventory.inventory_balance(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,lpn_id) REFERENCES inventory.inventory_lpn(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,lot_id) REFERENCES inventory.inventory_lot(tenant_id,warehouse_id,id),
    FOREIGN KEY (warehouse_id,location_id) REFERENCES facility.location_master(warehouse_id,id)
);

CREATE TABLE wave.wave_release (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    plan_id bigint NOT NULL,
    status varchar(10) NOT NULL CHECK (status IN ('RELEASED','CANCELLED')),
    request_key varchar(120) NOT NULL,
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,wave_id,id),
    UNIQUE (tenant_id,warehouse_id,request_key),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,plan_id) REFERENCES wave.wave_plan(tenant_id,warehouse_id,wave_id,id)
);

CREATE UNIQUE INDEX wave_live_release_idx ON wave.wave_release(tenant_id,warehouse_id,wave_id) WHERE status='RELEASED';
CREATE TABLE wave.order_commitment (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    release_id bigint NOT NULL,
    order_id bigint NOT NULL,
    release_request_id bigint NOT NULL REFERENCES outbound.order_release_request(id),
    active boolean NOT NULL DEFAULT true,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,wave_id,id),
    UNIQUE (tenant_id,warehouse_id,wave_id,release_id,order_id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,release_id) REFERENCES wave.wave_release(tenant_id,warehouse_id,wave_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,order_id) REFERENCES outbound.outbound_order(tenant_id,warehouse_id,id)
);

CREATE UNIQUE INDEX wave_live_order_commitment_idx ON wave.order_commitment(tenant_id,warehouse_id,order_id) WHERE active;

CREATE TABLE wave.allocation_result (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    plan_id bigint NOT NULL,
    candidate_id bigint NOT NULL,
    release_id bigint NOT NULL,
    reservation_id bigint NOT NULL,
    order_id bigint NOT NULL,
    line_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    active boolean NOT NULL DEFAULT true,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,wave_id,id),
    UNIQUE (tenant_id,warehouse_id,release_id,candidate_id),
    UNIQUE (tenant_id,warehouse_id,reservation_id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,release_id) REFERENCES wave.wave_release(tenant_id,warehouse_id,wave_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,plan_id,candidate_id) REFERENCES wave.allocation_candidate(tenant_id,warehouse_id,wave_id,plan_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,reservation_id) REFERENCES inventory.reservation(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,order_id,line_id) REFERENCES outbound.outbound_order_line(tenant_id,warehouse_id,order_id,id)
);

CREATE TABLE wave.pick_detail (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    allocation_id bigint NOT NULL,
    task_id bigint NOT NULL,
    item_id bigint NOT NULL,
    location_id bigint NOT NULL,
    lpn_id bigint NOT NULL,
    lot_id bigint,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    base_uom varchar(16) NOT NULL,
    picking_method varchar(8) NOT NULL CHECK (picking_method IN ('EACH','CASE','PALLET')),
    dependency_status varchar(8) NOT NULL CHECK (dependency_status='READY'),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,allocation_id),
    UNIQUE (tenant_id,warehouse_id,task_id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,allocation_id) REFERENCES wave.allocation_result(tenant_id,warehouse_id,wave_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,task_id) REFERENCES task.work_task(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,lpn_id) REFERENCES inventory.inventory_lpn(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,lot_id) REFERENCES inventory.inventory_lot(tenant_id,warehouse_id,id),
    FOREIGN KEY (warehouse_id,location_id) REFERENCES facility.location_master(warehouse_id,id),
    FOREIGN KEY (tenant_id,item_id) REFERENCES master.item_master(tenant_id,id)
);

CREATE TABLE wave.shortage (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    plan_id bigint NOT NULL,
    detail_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    shortage_code varchar(40) NOT NULL,
    disposition varchar(10) NOT NULL CHECK (disposition IN ('BLOCK','LEAVE_OPEN','BACKORDER')),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,wave_id,plan_id,id),
    UNIQUE (tenant_id,warehouse_id,plan_id,detail_id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,plan_id,detail_id) REFERENCES wave.plan_detail(tenant_id,warehouse_id,wave_id,plan_id,id)
);

CREATE TABLE wave.replenishment_requirement (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    plan_id bigint NOT NULL,
    shortage_id bigint NOT NULL,
    reserve_quantity numeric(24,6) NOT NULL CHECK (reserve_quantity>0),
    status varchar(8) NOT NULL CHECK (status='REQUIRED'),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,shortage_id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,plan_id,shortage_id) REFERENCES wave.shortage(tenant_id,warehouse_id,wave_id,plan_id,id)
);

CREATE TABLE wave.wave_exception (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    diagnostic_code varchar(40) NOT NULL,
    detail varchar(500) NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id) REFERENCES wave.wave_header(tenant_id,warehouse_id,id)
);

CREATE TABLE wave.wave_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    action varchar(24) NOT NULL,
    previous_status varchar(16),
    status varchar(16) NOT NULL,
    wave_version bigint NOT NULL,
    notes varchar(500),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id) REFERENCES wave.wave_header(tenant_id,warehouse_id,id)
);

CREATE TABLE wave.release_attempt (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    plan_version bigint NOT NULL CHECK (plan_version>0),
    request_key varchar(120) NOT NULL,
    success boolean NOT NULL,
    release_id bigint,
    detail varchar(500),
    CHECK ((success AND release_id IS NOT NULL AND detail IS NULL) OR (NOT success AND release_id IS NULL AND detail IS NOT NULL)),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,request_key),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,release_id) REFERENCES wave.wave_release(tenant_id,warehouse_id,wave_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id) REFERENCES wave.wave_header(tenant_id,warehouse_id,id)
);


ALTER TABLE task.work_task DROP CONSTRAINT work_task_task_type_check;
ALTER TABLE task.work_task ADD CHECK (task_type IN ('PUTAWAY','PICK'));
ALTER TABLE task.work_task DROP CONSTRAINT work_task_status_check;
ALTER TABLE task.work_task ADD CHECK (status IN ('READY','ASSIGNED','IN_PROGRESS','COMPLETED','CANCELLED','EXCEPTION'));
ALTER TABLE task.task_status_history DROP CONSTRAINT task_status_history_status_check;
ALTER TABLE task.task_status_history ADD CHECK (status IN ('READY','ASSIGNED','IN_PROGRESS','COMPLETED','CANCELLED','EXCEPTION'));

CREATE INDEX wave_header_status_idx ON wave.wave_header(tenant_id,warehouse_id,status,id);
CREATE INDEX wave_active_line_idx ON wave.wave_demand(tenant_id,warehouse_id,line_id,wave_id) WHERE active;
CREATE INDEX wave_candidate_plan_idx ON wave.allocation_candidate(tenant_id,warehouse_id,wave_id,plan_id,request_id);
CREATE INDEX wave_order_commitment_release_idx ON wave.order_commitment(tenant_id,warehouse_id,release_id);
CREATE INDEX wave_history_idx ON wave.wave_history(tenant_id,warehouse_id,wave_id,id DESC);

GRANT USAGE ON SCHEMA wave TO warehouse_runtime;
GRANT SELECT, INSERT ON ALL TABLES IN SCHEMA wave TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA wave TO warehouse_runtime;
GRANT UPDATE (status,active_plan_id,hold_from,notes,updated_at,version) ON wave.wave_header TO warehouse_runtime;
GRANT UPDATE (active,quantity) ON wave.wave_demand TO warehouse_runtime;
GRANT UPDATE (active) ON wave.order_commitment,wave.allocation_result TO warehouse_runtime;
GRANT UPDATE (status,version) ON wave.wave_release TO warehouse_runtime;

INSERT INTO iam.permission_master (code,name,global_only) VALUES
   ('wave.read','View wave operations',false),('wave.create','Create and edit wave demand',false),
   ('wave.plan','Plan and replan waves',false),('wave.release','Authorize wave release',false),
   ('wave.hold','Hold and resume waves',false),('wave.cancel','Cancel waves and reverse unstarted release',false),
   ('wave.template','Manage wave templates and policies',false),('wave.diagnostics','View allocation diagnostics',false);
INSERT INTO iam.role_permission (role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE p.code LIKE 'wave.%' AND (r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN','WAREHOUSE_MANAGER')
    OR (r.code='WAREHOUSE_VIEWER' AND p.code='wave.read'));
