CREATE SCHEMA outbound;

CREATE TABLE outbound.order_type (
    code varchar(24) PRIMARY KEY,
    name varchar(80) NOT NULL
);
INSERT INTO outbound.order_type VALUES
    ('STORE_REPLENISHMENT', 'Store Replenishment'),
    ('ECOMMERCE', 'Ecommerce'),
    ('CUSTOMER', 'Customer'),
    ('WHOLESALE', 'Wholesale'),
    ('TRANSFER', 'Transfer'),
    ('VENDOR_RETURN', 'Vendor Return'),
    ('SPECIAL', 'Special');

CREATE TABLE outbound.order_priority (
    code varchar(16) PRIMARY KEY,
    name varchar(80) NOT NULL,
    rank smallint NOT NULL UNIQUE CHECK (rank BETWEEN 1 AND 99)
);
INSERT INTO outbound.order_priority VALUES ('URGENT','Urgent',1), ('HIGH','High',2), ('NORMAL','Normal',3), ('LOW','Low',4);

CREATE TABLE outbound.order_service_level (
    code varchar(16) PRIMARY KEY,
    name varchar(80) NOT NULL
);
INSERT INTO outbound.order_service_level VALUES ('STANDARD','Standard'), ('EXPRESS','Express'), ('APPOINTMENT','Delivery appointment');

CREATE TABLE outbound.outbound_order (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    code varchar(80) NOT NULL CHECK (btrim(code) <> ''),
    source_system varchar(8) NOT NULL CHECK (source_system IN ('MANUAL','RMS','OMS','ERP','SPLIT')),
    external_reference varchar(120),
    source_fingerprint char(64),
    order_type varchar(24) NOT NULL REFERENCES outbound.order_type(code),
    priority varchar(16) NOT NULL REFERENCES outbound.order_priority(code),
    service_level varchar(16) NOT NULL REFERENCES outbound.order_service_level(code),
    customer_id bigint,
    store_id bigint,
    supplier_id bigint,
    destination_warehouse_id bigint,
    destination_company_id bigint,
    destination_address_id bigint,
    route_id bigint,
    event_code varchar(60),
    requested_ship_date date NOT NULL,
    late_ship_date date NOT NULL,
    delivery_date date,
    delivery_instructions varchar(500),
    status varchar(16) NOT NULL CHECK (status IN ('DRAFT','OPEN','CANCELLED','SPLIT')),
    validated_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id),
    UNIQUE (tenant_id, warehouse_id, code),
    CHECK (late_ship_date >= requested_ship_date AND (delivery_date IS NULL OR delivery_date >= requested_ship_date)),
    CHECK ((external_reference IS NULL)=(source_fingerprint IS NULL)),
    CHECK ((source_system IN ('RMS','OMS','ERP')) = (external_reference IS NOT NULL)),
    CHECK ((destination_warehouse_id IS NULL)=(destination_company_id IS NULL)),
    CHECK (destination_warehouse_id IS NULL OR destination_warehouse_id <> warehouse_id),
    CHECK ((order_type='TRANSFER')=(destination_warehouse_id IS NOT NULL)),
    CHECK (status <> 'OPEN' OR validated_at IS NOT NULL),
    FOREIGN KEY (tenant_id,customer_id) REFERENCES master.customer_master(tenant_id,id),
    FOREIGN KEY (tenant_id,store_id) REFERENCES master.store_master(tenant_id,id),
    FOREIGN KEY (tenant_id,supplier_id) REFERENCES master.supplier_master(tenant_id,id),
    FOREIGN KEY (tenant_id,destination_address_id) REFERENCES master.address_master(tenant_id,id),
    FOREIGN KEY (tenant_id,route_id) REFERENCES master.route_master(tenant_id,id),
    FOREIGN KEY (destination_company_id,tenant_id) REFERENCES tenant.company_master(id,tenant_id),
    FOREIGN KEY (destination_warehouse_id,destination_company_id) REFERENCES facility.warehouse_master(id,company_id)
);

CREATE UNIQUE INDEX outbound_external_ref_idx ON outbound.outbound_order(tenant_id,warehouse_id,source_system,external_reference)
    WHERE external_reference IS NOT NULL;
CREATE INDEX outbound_planner_idx ON outbound.outbound_order(tenant_id,warehouse_id,status,requested_ship_date,priority,id);

CREATE TABLE outbound.outbound_order_line (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    order_id bigint NOT NULL,
    line_reference varchar(80) NOT NULL CHECK (btrim(line_reference)<>''),
    item_id bigint NOT NULL,
    item_code varchar(80) NOT NULL,
    requested_uom varchar(16) NOT NULL,
    base_uom varchar(16) NOT NULL,
    conversion_factor numeric(18,6) NOT NULL CHECK (conversion_factor>0),
    item_version bigint NOT NULL CHECK (item_version>=0),
    conversion_version bigint CHECK (conversion_version>=0),
    requested_quantity numeric(24,6) NOT NULL CHECK (requested_quantity>0),
    ordered_quantity numeric(24,6) NOT NULL CHECK (ordered_quantity=requested_quantity*conversion_factor),
    lot_code varchar(80),
    min_shelf_life_days int NOT NULL CHECK (min_shelf_life_days BETWEEN 0 AND 36500),
    status varchar(12) NOT NULL CHECK (status IN ('DRAFT','OPEN','BACKORDERED','CANCELLED','SPLIT')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, order_id, id),
    UNIQUE (tenant_id, warehouse_id, order_id, id, ordered_quantity),
    UNIQUE (tenant_id, warehouse_id, order_id, line_reference),
    UNIQUE NULLS NOT DISTINCT (tenant_id,warehouse_id,order_id,item_id,lot_code,min_shelf_life_days),
    FOREIGN KEY (tenant_id, warehouse_id, order_id) REFERENCES outbound.outbound_order(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id,item_id) REFERENCES master.item_master(tenant_id,id)
);

CREATE TABLE outbound.order_fulfillment (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    order_id bigint NOT NULL,
    line_id bigint NOT NULL,
    ordered_quantity numeric(24,6) NOT NULL,
    planned_quantity numeric(24,6) NOT NULL DEFAULT 0 CHECK (planned_quantity>=0),
    allocated_quantity numeric(24,6) NOT NULL DEFAULT 0 CHECK (allocated_quantity>=0),
    picked_quantity numeric(24,6) NOT NULL DEFAULT 0 CHECK (picked_quantity>=0),
    packed_quantity numeric(24,6) NOT NULL DEFAULT 0 CHECK (packed_quantity>=0),
    shipped_quantity numeric(24,6) NOT NULL DEFAULT 0 CHECK (shipped_quantity>=0),
    cancelled_quantity numeric(24,6) NOT NULL DEFAULT 0 CHECK (cancelled_quantity>=0),
    split_quantity numeric(24,6) NOT NULL DEFAULT 0 CHECK (split_quantity>=0),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (planned_quantity+allocated_quantity+cancelled_quantity+split_quantity<=ordered_quantity),
    CHECK (shipped_quantity<=packed_quantity AND packed_quantity<=picked_quantity AND picked_quantity<=allocated_quantity),
    UNIQUE (tenant_id,warehouse_id,line_id),
    FOREIGN KEY (tenant_id,warehouse_id,order_id,line_id,ordered_quantity)
        REFERENCES outbound.outbound_order_line(tenant_id,warehouse_id,order_id,id,ordered_quantity)
);

CREATE TABLE outbound.order_address (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    order_id bigint NOT NULL,
    order_version bigint NOT NULL CHECK (order_version>=0),
    master_address_id bigint,
    master_version bigint,
    destination_code varchar(60),
    name varchar(160),
    line1 varchar(200),
    line2 varchar(200),
    city varchar(120),
    region varchar(120),
    postal_code varchar(30),
    country_code varchar(2),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,order_id,order_version),
    FOREIGN KEY (tenant_id, warehouse_id, order_id) REFERENCES outbound.outbound_order(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id,master_address_id) REFERENCES master.address_master(tenant_id,id),
    CHECK ((master_address_id IS NULL)=(master_version IS NULL))
);

CREATE TABLE outbound.order_route (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    order_id bigint NOT NULL,
    order_version bigint NOT NULL CHECK (order_version>=0),
    route_id bigint NOT NULL,
    master_version bigint NOT NULL CHECK (master_version>=0),
    route_code varchar(60) NOT NULL,
    origin_address_id bigint NOT NULL,
    destination_address_id bigint NOT NULL,
    carrier_id bigint,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,order_id,order_version),
    FOREIGN KEY (tenant_id, warehouse_id, order_id) REFERENCES outbound.outbound_order(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id,route_id) REFERENCES master.route_master(tenant_id,id),
    FOREIGN KEY (tenant_id,origin_address_id) REFERENCES master.address_master(tenant_id,id),
    FOREIGN KEY (tenant_id,destination_address_id) REFERENCES master.address_master(tenant_id,id),
    FOREIGN KEY (tenant_id,carrier_id) REFERENCES master.carrier_master(tenant_id,id)
);

CREATE TABLE outbound.order_status_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    order_id bigint NOT NULL,
    line_id bigint,
    previous_status varchar(16),
    status varchar(16) NOT NULL,
    action varchar(24) NOT NULL,
    reason_code_id bigint,
    notes varchar(500),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, warehouse_id, order_id) REFERENCES outbound.outbound_order(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, order_id, line_id)
        REFERENCES outbound.outbound_order_line(tenant_id, warehouse_id, order_id, id),
    FOREIGN KEY (tenant_id, reason_code_id) REFERENCES master.reason_code(tenant_id,id)
);

CREATE TABLE outbound.order_hold (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    order_id bigint NOT NULL,
    reason_code_id bigint NOT NULL,
    notes varchar(500) NOT NULL CHECK (btrim(notes)<>''),
    released_by bigint REFERENCES iam.user_profile(id),
    released_at timestamptz,
    release_notes varchar(500),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((released_at IS NULL)=(released_by IS NULL)),
    UNIQUE (tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id),
    FOREIGN KEY (tenant_id, warehouse_id, order_id) REFERENCES outbound.outbound_order(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, reason_code_id) REFERENCES master.reason_code(tenant_id,id)
);

CREATE UNIQUE INDEX outbound_active_hold_reason_idx ON outbound.order_hold(tenant_id,warehouse_id,order_id,reason_code_id)
    WHERE released_at IS NULL;

CREATE TABLE outbound.order_exception (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    order_id bigint NOT NULL,
    line_id bigint,
    diagnostic_code varchar(50) NOT NULL,
    severity varchar(8) NOT NULL CHECK (severity IN ('BLOCK','WARNING')),
    detail varchar(500) NOT NULL CHECK (btrim(detail)<>''),
    status varchar(10) NOT NULL CHECK (status IN ('OPEN','RESOLVED')),
    resolved_by bigint REFERENCES iam.user_profile(id),
    resolved_at timestamptz,
    resolution varchar(500),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((status='RESOLVED')=(resolved_at IS NOT NULL AND resolved_by IS NOT NULL AND resolution IS NOT NULL)),
    UNIQUE (tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id),
    FOREIGN KEY (tenant_id, warehouse_id, order_id) REFERENCES outbound.outbound_order(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, order_id, line_id)
        REFERENCES outbound.outbound_order_line(tenant_id, warehouse_id, order_id, id)
);

CREATE UNIQUE INDEX outbound_open_exception_idx ON outbound.order_exception
    (tenant_id,warehouse_id,order_id,line_id,diagnostic_code) NULLS NOT DISTINCT WHERE status='OPEN';

CREATE TABLE outbound.order_split (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    order_id bigint NOT NULL,
    line_id bigint NOT NULL,
    child_order_id bigint NOT NULL,
    child_line_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    reason_code_id bigint NOT NULL,
    notes varchar(500) NOT NULL CHECK (btrim(notes)<>''),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (order_id<>child_order_id),
    UNIQUE (tenant_id,warehouse_id,child_line_id),
    FOREIGN KEY (tenant_id, warehouse_id, order_id, line_id)
        REFERENCES outbound.outbound_order_line(tenant_id, warehouse_id, order_id, id),
    FOREIGN KEY (tenant_id,warehouse_id,child_order_id,child_line_id)
        REFERENCES outbound.outbound_order_line(tenant_id,warehouse_id,order_id,id),
    FOREIGN KEY (tenant_id, reason_code_id) REFERENCES master.reason_code(tenant_id,id)
);

CREATE TABLE outbound.order_backorder (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    order_id bigint NOT NULL,
    line_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    reason_code_id bigint NOT NULL,
    notes varchar(500) NOT NULL CHECK (btrim(notes)<>''),
    review_date date NOT NULL,
    status varchar(10) NOT NULL CHECK (status IN ('OPEN','REOPENED','CANCELLED')),
    closed_at timestamptz,
    closed_by bigint REFERENCES iam.user_profile(id),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((status='OPEN')=(closed_at IS NULL AND closed_by IS NULL)),
    UNIQUE (tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id),
    FOREIGN KEY (tenant_id, warehouse_id, order_id, line_id)
        REFERENCES outbound.outbound_order_line(tenant_id, warehouse_id, order_id, id),
    FOREIGN KEY (tenant_id, reason_code_id) REFERENCES master.reason_code(tenant_id,id)
);

CREATE UNIQUE INDEX outbound_active_backorder_line_idx ON outbound.order_backorder(tenant_id,warehouse_id,line_id) WHERE status='OPEN';

CREATE TABLE outbound.order_cancellation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    order_id bigint NOT NULL,
    line_id bigint NOT NULL,
    reason_code_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    notes varchar(500) NOT NULL CHECK (btrim(notes)<>''),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, warehouse_id, order_id, line_id)
        REFERENCES outbound.outbound_order_line(tenant_id, warehouse_id, order_id, id),
    FOREIGN KEY (tenant_id, reason_code_id) REFERENCES master.reason_code(tenant_id,id)
);

CREATE TABLE outbound.order_release_request (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    order_id bigint NOT NULL,
    planning_reference varchar(120) NOT NULL CHECK (btrim(planning_reference)<>''),
    status varchar(10) NOT NULL CHECK (status IN ('REQUESTED','CANCELLED','RELEASED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,order_id,planning_reference),
    FOREIGN KEY (tenant_id, warehouse_id, order_id) REFERENCES outbound.outbound_order(tenant_id, warehouse_id, id)
);

CREATE UNIQUE INDEX outbound_live_release_request_idx ON outbound.order_release_request(tenant_id,warehouse_id,order_id)
    WHERE status='REQUESTED';

CREATE TABLE outbound.order_eligibility_result (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    order_id bigint NOT NULL,
    order_version bigint NOT NULL CHECK (order_version>=0),
    eligible boolean NOT NULL,
    planning_date date NOT NULL,
    policy_revision bigint NOT NULL CHECK (policy_revision>=0),
    decisions jsonb NOT NULL CHECK (jsonb_typeof(decisions)='object'),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, warehouse_id, order_id) REFERENCES outbound.outbound_order(tenant_id, warehouse_id, id)
);

CREATE INDEX outbound_eligibility_history_idx ON outbound.order_eligibility_result(tenant_id,warehouse_id,order_id,id DESC);

CREATE TABLE outbound.order_import_batch (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    source_system varchar(8) NOT NULL CHECK (source_system IN ('RMS','OMS','ERP')),
    control_reference varchar(120) NOT NULL CHECK (btrim(control_reference)<>''),
    format varchar(4) NOT NULL CHECK (format IN ('JSON','CSV')),
    row_count int NOT NULL CHECK (row_count BETWEEN 1 AND 300),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id),
    UNIQUE (tenant_id,warehouse_id,source_system,control_reference)
);

CREATE TABLE outbound.order_import_record (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    batch_id bigint NOT NULL,
    row_number int NOT NULL CHECK (row_number>0),
    external_reference varchar(120),
    payload jsonb NOT NULL,
    order_id bigint,
    status varchar(10) NOT NULL CHECK (status IN ('PENDING','IMPORTED','FAILED','DUPLICATE')),
    attempt int NOT NULL DEFAULT 0 CHECK (attempt>=0),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id),
    UNIQUE (tenant_id,warehouse_id,batch_id,row_number),
    UNIQUE (tenant_id,warehouse_id,batch_id,id),
    CHECK ((status IN ('IMPORTED','DUPLICATE'))=(order_id IS NOT NULL)),
    FOREIGN KEY (tenant_id,warehouse_id,batch_id) REFERENCES outbound.order_import_batch(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id, warehouse_id, order_id) REFERENCES outbound.outbound_order(tenant_id, warehouse_id, id)
);

CREATE TABLE outbound.order_import_error (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    record_id bigint NOT NULL,
    batch_id bigint NOT NULL,
    attempt int NOT NULL CHECK (attempt>0),
    diagnostic_code varchar(50) NOT NULL,
    field varchar(120),
    detail varchar(500) NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id,batch_id,record_id) REFERENCES outbound.order_import_record(tenant_id,warehouse_id,batch_id,id)
);

CREATE INDEX outbound_import_error_batch_idx ON outbound.order_import_error(tenant_id,warehouse_id,batch_id,record_id);

CREATE INDEX outbound_status_history_idx ON outbound.order_status_history(tenant_id,warehouse_id,order_id,id DESC);
CREATE INDEX outbound_line_order_idx ON outbound.outbound_order_line(tenant_id,warehouse_id,order_id,id);
CREATE INDEX outbound_open_exception_order_idx ON outbound.order_exception(tenant_id,warehouse_id,order_id) WHERE status='OPEN';

GRANT USAGE ON SCHEMA outbound TO warehouse_runtime;
GRANT SELECT ON ALL TABLES IN SCHEMA outbound TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA outbound TO warehouse_runtime;
GRANT INSERT ON outbound.outbound_order, outbound.outbound_order_line, outbound.order_address, outbound.order_route,
    outbound.order_status_history, outbound.order_hold, outbound.order_exception, outbound.order_split,
    outbound.order_backorder, outbound.order_cancellation, outbound.order_eligibility_result, outbound.order_import_batch,
    outbound.order_import_record, outbound.order_import_error TO warehouse_runtime;
GRANT INSERT (tenant_id,warehouse_id,order_id,line_id,ordered_quantity) ON outbound.order_fulfillment TO warehouse_runtime;
GRANT UPDATE (priority,service_level,customer_id,store_id,supplier_id,destination_warehouse_id,destination_company_id,
    destination_address_id,route_id,event_code,requested_ship_date,late_ship_date,delivery_date,delivery_instructions,
    status,validated_at,updated_at,version) ON outbound.outbound_order TO warehouse_runtime;
GRANT UPDATE (status,version) ON outbound.outbound_order_line TO warehouse_runtime;
GRANT UPDATE (cancelled_quantity,split_quantity,updated_at,version) ON outbound.order_fulfillment TO warehouse_runtime;
GRANT UPDATE (released_by,released_at,release_notes,version) ON outbound.order_hold TO warehouse_runtime;
GRANT UPDATE (status,resolved_by,resolved_at,resolution,version) ON outbound.order_exception TO warehouse_runtime;
GRANT UPDATE (status,closed_at,closed_by,version) ON outbound.order_backorder TO warehouse_runtime;
GRANT UPDATE (order_id,status,attempt,version) ON outbound.order_import_record TO warehouse_runtime;

INSERT INTO iam.permission_master (code, name, global_only) VALUES
    ('outbound.read', 'View outbound demand', false),
    ('outbound.create', 'Create outbound orders', false),
    ('outbound.modify', 'Amend and validate outbound orders', false),
    ('outbound.import', 'Import and retry external outbound orders', false),
    ('outbound.hold', 'Place and release outbound holds', false),
    ('outbound.cancel', 'Cancel outbound demand', false),
    ('outbound.split', 'Split outbound demand', false),
    ('outbound.backorder', 'Manage outbound backorders', false),
    ('outbound.evaluate', 'Evaluate wave eligibility', false),
    ('outbound.diagnostics', 'Inspect outbound diagnostics', false),
    ('outbound.policy', 'Configure outbound planning policy', false);
INSERT INTO iam.role_permission (role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE p.code LIKE 'outbound.%' AND (r.code='PLATFORM_ADMIN'
    OR (r.code IN ('TENANT_ADMIN','WAREHOUSE_MANAGER') AND p.global_only=false)
    OR (r.code='WAREHOUSE_VIEWER' AND p.code='outbound.read'));
