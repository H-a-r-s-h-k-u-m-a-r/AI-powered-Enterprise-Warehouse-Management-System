CREATE SCHEMA shipping;
CREATE SCHEMA loading;
CREATE SCHEMA yard;
CREATE SCHEMA transport;

CREATE TABLE shipping.policy (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    revision bigint NOT NULL CHECK (revision>0),
    allow_partial boolean NOT NULL,
    require_seal boolean NOT NULL,
    require_manifest boolean NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,revision),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE yard.trailer (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    code varchar(80) NOT NULL CHECK (btrim(code)<>''),
    carrier_id bigint NOT NULL,
    equipment varchar(8) NOT NULL CHECK (equipment IN ('DRY','REEFER','FLATBED')),
    max_weight_g numeric(18,6) NOT NULL CHECK (max_weight_g>0),
    max_volume_mm3 numeric(38,6) NOT NULL CHECK (max_volume_mm3>0),
    length_mm numeric(18,6) NOT NULL CHECK (length_mm>0),
    width_mm numeric(18,6) NOT NULL CHECK (width_mm>0),
    height_mm numeric(18,6) NOT NULL CHECK (height_mm>0),
    hazmat_allowed boolean NOT NULL,
    pallet_allowed boolean NOT NULL,
    active boolean NOT NULL,
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,code),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id),
    FOREIGN KEY (tenant_id,carrier_id) REFERENCES master.carrier_master(tenant_id,id)
);

CREATE TABLE yard.gate (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    location_id bigint NOT NULL,
    active boolean NOT NULL,
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,location_id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id),
    FOREIGN KEY (warehouse_id,location_id) REFERENCES facility.location_master(warehouse_id,id)
);

CREATE TABLE yard.trailer_visit (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    trailer_id bigint NOT NULL,
    arrival_gate_id bigint NOT NULL,
    temperature_c numeric(8,3) CHECK (temperature_c BETWEEN -100 AND 100),
    status varchar(10) NOT NULL DEFAULT 'ARRIVED' CHECK (status IN ('ARRIVED','DEPARTED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,trailer_id) REFERENCES yard.trailer(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,arrival_gate_id) REFERENCES yard.gate(tenant_id,warehouse_id,id)
);

CREATE UNIQUE INDEX live_trailer_visit_idx ON yard.trailer_visit(tenant_id,warehouse_id,trailer_id) WHERE status='ARRIVED';

ALTER TABLE inbound.dock_appointment ADD COLUMN direction varchar(8) NOT NULL DEFAULT 'INBOUND';
ALTER TABLE inbound.dock_appointment ADD COLUMN outbound_visit_id bigint;
ALTER TABLE inbound.dock_appointment ADD COLUMN correlation_id uuid;
ALTER TABLE inbound.dock_appointment ADD CHECK (direction IN ('INBOUND','OUTBOUND') AND (direction='OUTBOUND')=(outbound_visit_id IS NOT NULL));
ALTER TABLE inbound.dock_appointment ADD FOREIGN KEY (tenant_id,warehouse_id,outbound_visit_id) REFERENCES yard.trailer_visit(tenant_id,warehouse_id,id);
CREATE UNIQUE INDEX outbound_live_dock_visit_idx ON inbound.dock_appointment(tenant_id,warehouse_id,outbound_visit_id)
    WHERE direction='OUTBOUND' AND status IN ('SCHEDULED','ARRIVED');
CREATE UNIQUE INDEX outbound_dock_occupancy_idx ON inbound.dock_appointment(tenant_id,warehouse_id,dock_location_id)
    WHERE direction='OUTBOUND' AND status='ARRIVED';

CREATE TABLE yard.gate_transaction (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    visit_id bigint NOT NULL,
    gate_id bigint NOT NULL,
    action varchar(10) NOT NULL CHECK (action IN ('ARRIVE','DEPART')),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,visit_id,action),
    FOREIGN KEY (tenant_id,warehouse_id,visit_id) REFERENCES yard.trailer_visit(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,gate_id) REFERENCES yard.gate(tenant_id,warehouse_id,id)
);

CREATE TABLE yard.visit_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    visit_id bigint NOT NULL,
    action varchar(30) NOT NULL CHECK (btrim(action)<>''),
    appointment_id bigint,
    notes varchar(500),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,visit_id) REFERENCES yard.trailer_visit(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,appointment_id) REFERENCES inbound.dock_appointment(tenant_id,warehouse_id,id)
);

CREATE TABLE shipping.shipment (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    code varchar(80) NOT NULL CHECK (btrim(code)<>''),
    carrier_id bigint NOT NULL,
    route_code varchar(60),
    destination_code varchar(60) NOT NULL CHECK (btrim(destination_code)<>''),
    service_level varchar(24) NOT NULL CHECK (btrim(service_level)<>''),
    priority integer NOT NULL CHECK (priority BETWEEN 1 AND 999),
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    requested_ship_date date NOT NULL,
    late_ship_date date NOT NULL,
    allow_partial boolean NOT NULL,
    policy_revision bigint NOT NULL CHECK (policy_revision>=0),
    outbound_revision bigint NOT NULL CHECK (outbound_revision>=0),
    status varchar(12) NOT NULL DEFAULT 'PLANNED' CHECK (status IN ('PLANNED','CONFIRMED','CANCELLED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,code),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id),
    CHECK (starts_at<ends_at AND requested_ship_date<=late_ship_date),
    FOREIGN KEY (tenant_id,carrier_id) REFERENCES master.carrier_master(tenant_id,id)
);

CREATE TABLE shipping.shipment_carton (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    shipment_id bigint NOT NULL,
    carton_id bigint NOT NULL,
    active boolean NOT NULL DEFAULT true,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,shipment_id,id),
    UNIQUE (tenant_id,warehouse_id,shipment_id,carton_id),
    FOREIGN KEY (tenant_id,warehouse_id,shipment_id) REFERENCES shipping.shipment(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,carton_id) REFERENCES packing.carton(tenant_id,warehouse_id,id)
);

CREATE UNIQUE INDEX active_shipment_carton_idx ON shipping.shipment_carton(tenant_id,warehouse_id,carton_id) WHERE active;

CREATE TABLE shipping.shipment_line (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    shipment_id bigint NOT NULL,
    membership_id bigint NOT NULL,
    content_id bigint NOT NULL,
    order_id bigint NOT NULL,
    line_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    allocation_id bigint NOT NULL,
    balance_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,membership_id,content_id),
    FOREIGN KEY (tenant_id,warehouse_id,shipment_id,membership_id) REFERENCES shipping.shipment_carton(tenant_id,warehouse_id,shipment_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,content_id) REFERENCES packing.carton_content(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,allocation_id) REFERENCES wave.allocation_result(tenant_id,warehouse_id,wave_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,order_id,line_id) REFERENCES outbound.outbound_order_line(tenant_id,warehouse_id,order_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,balance_id) REFERENCES inventory.inventory_balance(tenant_id,warehouse_id,id)
);

CREATE TABLE shipping.shipment_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    shipment_id bigint NOT NULL,
    action varchar(30) NOT NULL CHECK (btrim(action)<>''),
    status varchar(12) NOT NULL CHECK (btrim(status)<>''),
    notes varchar(500),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,shipment_id) REFERENCES shipping.shipment(tenant_id,warehouse_id,id)
);

CREATE TABLE shipping.tracking_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    shipment_id bigint NOT NULL,
    event_code varchar(30) NOT NULL CHECK (btrim(event_code)<>''),
    notes varchar(500),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,shipment_id) REFERENCES shipping.shipment(tenant_id,warehouse_id,id)
);

CREATE TABLE loading.load_header (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    code varchar(80) NOT NULL CHECK (btrim(code)<>''),
    visit_id bigint NOT NULL,
    appointment_id bigint NOT NULL,
    carrier_id bigint NOT NULL,
    route_code varchar(60),
    destination_code varchar(60) NOT NULL CHECK (btrim(destination_code)<>''),
    service_level varchar(24) NOT NULL CHECK (btrim(service_level)<>''),
    policy_revision bigint NOT NULL CHECK (policy_revision>=0),
    status varchar(12) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSED','DISPATCHED','CANCELLED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,code),
    FOREIGN KEY (tenant_id,warehouse_id,visit_id) REFERENCES yard.trailer_visit(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,appointment_id) REFERENCES inbound.dock_appointment(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,carrier_id) REFERENCES master.carrier_master(tenant_id,id)
);

CREATE UNIQUE INDEX one_active_load_per_visit_idx ON loading.load_header(tenant_id,warehouse_id,visit_id) WHERE status IN ('OPEN','CLOSED');

CREATE TABLE loading.load_shipment (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    load_id bigint NOT NULL,
    shipment_id bigint NOT NULL,
    active boolean NOT NULL DEFAULT true,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,load_id,shipment_id),
    FOREIGN KEY (tenant_id,warehouse_id,load_id) REFERENCES loading.load_header(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,shipment_id) REFERENCES shipping.shipment(tenant_id,warehouse_id,id)
);

CREATE UNIQUE INDEX active_load_shipment_idx ON loading.load_shipment(tenant_id,warehouse_id,shipment_id) WHERE active;

CREATE TABLE loading.assignment (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    load_id bigint NOT NULL,
    shipment_id bigint NOT NULL,
    membership_id bigint NOT NULL,
    carton_id bigint NOT NULL,
    staging_location_id bigint NOT NULL,
    weight_g numeric(18,6) NOT NULL CHECK (weight_g>0),
    volume_mm3 numeric(38,6) NOT NULL CHECK (volume_mm3>0),
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    status varchar(10) NOT NULL DEFAULT 'ASSIGNED' CHECK (status IN ('ASSIGNED','LOADED','UNLOADED','REMOVED','SHIPPED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,load_id,shipment_id) REFERENCES loading.load_shipment(tenant_id,warehouse_id,load_id,shipment_id),
    FOREIGN KEY (tenant_id,warehouse_id,shipment_id,membership_id) REFERENCES shipping.shipment_carton(tenant_id,warehouse_id,shipment_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,carton_id) REFERENCES packing.carton(tenant_id,warehouse_id,id),
    FOREIGN KEY (warehouse_id,staging_location_id) REFERENCES facility.location_master(warehouse_id,id)
);

CREATE UNIQUE INDEX active_load_carton_idx ON loading.assignment(tenant_id,warehouse_id,carton_id) WHERE status<>'REMOVED';
CREATE INDEX load_assignment_queue_idx ON loading.assignment(tenant_id,warehouse_id,load_id,status,id);
CREATE INDEX shipment_line_wave_idx ON shipping.shipment_line(tenant_id,warehouse_id,wave_id,line_id);

CREATE TABLE loading.scan (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    load_id bigint NOT NULL,
    assignment_id bigint,
    action varchar(12) NOT NULL CHECK (btrim(action)<>''),
    trailer varchar(80) NOT NULL CHECK (btrim(trailer)<>''),
    dock varchar(80) NOT NULL CHECK (btrim(dock)<>''),
    carton varchar(80) NOT NULL CHECK (btrim(carton)<>''),
    accepted boolean NOT NULL,
    diagnostic_code varchar(40),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,load_id) REFERENCES loading.load_header(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,assignment_id) REFERENCES loading.assignment(tenant_id,warehouse_id,id),
    CHECK (NOT accepted OR (assignment_id IS NOT NULL AND diagnostic_code IS NULL))
);

GRANT USAGE ON SCHEMA shipping,loading,yard,transport TO warehouse_runtime;
GRANT SELECT,INSERT ON ALL TABLES IN SCHEMA shipping,loading,yard TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA shipping,loading,yard TO warehouse_runtime;
GRANT UPDATE (active) ON shipping.shipment_carton,loading.load_shipment TO warehouse_runtime;
GRANT UPDATE (status,version) ON shipping.shipment,loading.assignment,yard.trailer_visit TO warehouse_runtime;
GRANT UPDATE (status,version) ON loading.load_header TO warehouse_runtime;
GRANT UPDATE (active,version) ON yard.gate,yard.trailer TO warehouse_runtime;

INSERT INTO iam.permission_master (code,name,global_only) VALUES
    ('shipping.read','View shipments and transport work',false),
    ('shipping.plan','Plan staged outbound shipments',false),
    ('shipping.load_plan','Plan load membership and capacity',false),
    ('shipping.yard','Manage trailer visits, docks and gates',false),
    ('shipping.load','Scan cartons onto trailers',false),
    ('shipping.unload','Authorize controlled unloading',false),
    ('shipping.verify','Verify loads and resolve exceptions',false),
    ('shipping.close','Authorize trailer closure',false),
    ('shipping.reopen','Authorize trailer reopening',false),
    ('shipping.confirm','Authorize warehouse stock deduction by shipment',false),
    ('shipping.dispatch','Confirm gate departure',false),
    ('shipping.documents','Generate internal shipping documents',false),
    ('shipping.diagnostics','View shipping diagnostic evidence',false),
    ('shipping.configure','Manage shipping policy',false);
INSERT INTO iam.role_permission (role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE p.code LIKE 'shipping.%' AND (r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN','WAREHOUSE_MANAGER')
    OR (r.code='WAREHOUSE_VIEWER' AND p.code='shipping.read'));
