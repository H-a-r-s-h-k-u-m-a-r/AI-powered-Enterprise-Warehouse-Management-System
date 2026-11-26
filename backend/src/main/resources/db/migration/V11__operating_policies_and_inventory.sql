CREATE SCHEMA inventory;
CREATE SCHEMA event;

ALTER TABLE facility.location_master ADD CONSTRAINT warehouse_location_identity UNIQUE (warehouse_id, id);

CREATE TABLE config.operating_warehouse (
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    company_id bigint NOT NULL,
    PRIMARY KEY (tenant_id, warehouse_id),
    UNIQUE (warehouse_id),
    FOREIGN KEY (company_id, tenant_id) REFERENCES tenant.company_master(id, tenant_id),
    FOREIGN KEY (warehouse_id, company_id) REFERENCES facility.warehouse_master(id, company_id)
);

CREATE TABLE config.receiving_policy (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    revision bigint NOT NULL CHECK (revision > 0),
    over_receipt_percent numeric(7,4) NOT NULL CHECK (over_receipt_percent BETWEEN 0 AND 100),
    under_receipt varchar(8) NOT NULL CHECK (under_receipt IN ('BLOCK', 'EXCEPTION')),
    require_asn boolean NOT NULL,
    require_inspection boolean NOT NULL,
    require_lot boolean NOT NULL,
    require_serial boolean NOT NULL,
    min_expiry_days integer NOT NULL CHECK (min_expiry_days BETWEEN 0 AND 36500),
    allow_item_mix boolean NOT NULL,
    allow_lot_mix boolean NOT NULL,
    putaway_order varchar(16) NOT NULL CHECK (putaway_order IN ('PRIORITY', 'CONSOLIDATE')),
    default_priority integer NOT NULL CHECK (default_priority BETWEEN 1 AND 999),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, revision),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id)
);

CREATE TABLE config.location_profile (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    location_id bigint NOT NULL,
    kind varchar(12) NOT NULL CHECK (kind IN ('DOCK', 'RECEIVING', 'STORAGE')),
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    capacity numeric(24,6) CHECK (capacity > 0),
    weight_capacity_g numeric(24,6) CHECK (weight_capacity_g > 0),
    volume_capacity_mm3 numeric(30,6) CHECK (volume_capacity_mm3 > 0),
    temperature_c numeric(9,4) CHECK (temperature_c BETWEEN -100 AND 100),
    hazmat_allowed boolean NOT NULL,
    priority integer NOT NULL CHECK (priority BETWEEN 1 AND 999),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, location_id),
    CHECK (kind <> 'STORAGE' OR capacity IS NOT NULL),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id),
    FOREIGN KEY (warehouse_id, location_id) REFERENCES facility.location_master(warehouse_id, id)
);

CREATE TABLE inventory.inventory_lot (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    item_id bigint NOT NULL,
    code varchar(80) NOT NULL CHECK (btrim(code) <> ''),
    expiration_date date,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, item_id, code),
    UNIQUE (tenant_id, warehouse_id, item_id, id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES master.item_master(tenant_id, id)
);

CREATE TABLE inventory.inventory_lpn (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    code varchar(80) NOT NULL CHECK (btrim(code) <> ''),
    kind varchar(8) NOT NULL CHECK (kind IN ('CARTON', 'PALLET', 'LOOSE')),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, code),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id)
);

CREATE TABLE inventory.lpn_detail (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    lpn_id bigint NOT NULL,
    item_id bigint NOT NULL,
    lot_id bigint,
    received_quantity numeric(24,6) NOT NULL CHECK (received_quantity > 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, item_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, lpn_id) REFERENCES inventory.inventory_lpn(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES master.item_master(tenant_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, item_id, lot_id)
        REFERENCES inventory.inventory_lot(tenant_id, warehouse_id, item_id, id)
);

CREATE TABLE inventory.inventory_balance (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    detail_id bigint NOT NULL,
    location_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity > 0),
    status varchar(12) NOT NULL CHECK (status IN ('AVAILABLE', 'QUARANTINE', 'BLOCKED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, detail_id),
    FOREIGN KEY (tenant_id, warehouse_id, detail_id) REFERENCES inventory.lpn_detail(tenant_id, warehouse_id, id),
    FOREIGN KEY (warehouse_id, location_id) REFERENCES facility.location_master(warehouse_id, id)
);

CREATE TABLE inventory.inventory_serial (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    item_id bigint NOT NULL,
    detail_id bigint NOT NULL,
    code varchar(80) NOT NULL CHECK (btrim(code) <> ''),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, item_id, code),
    FOREIGN KEY (tenant_id, warehouse_id, item_id, detail_id)
        REFERENCES inventory.lpn_detail(tenant_id, warehouse_id, item_id, id)
);

CREATE TABLE inventory.inventory_transaction (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    balance_id bigint NOT NULL,
    action varchar(8) NOT NULL CHECK (action IN ('RECEIVE', 'MOVE', 'RESTATUS')),
    from_location_id bigint,
    to_location_id bigint NOT NULL,
    from_status varchar(12) CHECK (from_status IN ('AVAILABLE', 'QUARANTINE', 'BLOCKED')),
    to_status varchar(12) NOT NULL CHECK (to_status IN ('AVAILABLE', 'QUARANTINE', 'BLOCKED')),
    quantity numeric(24,6) NOT NULL CHECK (quantity > 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, warehouse_id, balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id),
    FOREIGN KEY (warehouse_id, from_location_id) REFERENCES facility.location_master(warehouse_id, id),
    FOREIGN KEY (warehouse_id, to_location_id) REFERENCES facility.location_master(warehouse_id, id),
    CHECK ((action = 'RECEIVE' AND from_location_id IS NULL AND from_status IS NULL)
        OR (action = 'MOVE' AND from_location_id <> to_location_id AND from_status = to_status
            AND from_location_id IS NOT NULL AND from_status IS NOT NULL)
        OR (action = 'RESTATUS' AND from_location_id = to_location_id AND from_status <> to_status
            AND from_location_id IS NOT NULL AND from_status IS NOT NULL))
);

CREATE TABLE inventory.inventory_hold (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    balance_id bigint NOT NULL,
    reason varchar(24) NOT NULL CHECK (reason IN ('INSPECTION', 'DAMAGE', 'INSPECTION_FAILED')),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    released_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, warehouse_id, balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id)
);

CREATE TABLE event.outbox_event (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    event_type varchar(80) NOT NULL CHECK (btrim(event_type) <> ''),
    aggregate_type varchar(40) NOT NULL,
    aggregate_id bigint NOT NULL CHECK (aggregate_id > 0),
    correlation_id uuid NOT NULL,
    payload jsonb NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id)
);

CREATE TABLE event.operation_key (
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    operation varchar(40) NOT NULL,
    request_key varchar(120) NOT NULL CHECK (btrim(request_key) <> ''),
    fingerprint char(64) NOT NULL,
    response jsonb NOT NULL CHECK (jsonb_typeof(response) = 'object'),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id, warehouse_id, operation, request_key),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id)
);

CREATE INDEX inventory_balance_location_idx ON inventory.inventory_balance (tenant_id, warehouse_id, location_id);
CREATE INDEX inventory_transaction_balance_idx ON inventory.inventory_transaction (tenant_id, warehouse_id, balance_id, id);
CREATE UNIQUE INDEX inventory_single_receive_idx ON inventory.inventory_transaction (tenant_id, warehouse_id, balance_id)
    WHERE action = 'RECEIVE';
CREATE UNIQUE INDEX inventory_active_hold_idx ON inventory.inventory_hold (tenant_id, warehouse_id, balance_id)
    WHERE released_at IS NULL;
CREATE INDEX outbox_scope_idx ON event.outbox_event (tenant_id, warehouse_id, id);

INSERT INTO iam.permission_master (code, name, global_only) VALUES
    ('inbound.read', 'Read inbound planning', false),
    ('inbound.write', 'Manage inbound orders and shipments', false),
    ('receiving.execute', 'Receive and complete receipts', false),
    ('quality.read', 'Read quality inspections', false),
    ('quality.execute', 'Resolve quality inspections', false),
    ('inventory.read', 'Read stock balances and movement history', false),
    ('putaway.read', 'Read putaway planning and tasks', false),
    ('putaway.execute', 'Plan and execute putaway', false),
    ('inbound.policy.write', 'Configure receiving policies and locations', false);

INSERT INTO iam.role_permission (role_id, permission_id)
SELECT role.id, permission.id FROM iam.role_master role CROSS JOIN iam.permission_master permission
WHERE role.code IN ('PLATFORM_ADMIN', 'TENANT_ADMIN', 'TENANT_AUDITOR', 'WAREHOUSE_MANAGER', 'WAREHOUSE_VIEWER')
  AND permission.code IN ('inbound.read', 'inbound.write', 'receiving.execute', 'quality.read', 'quality.execute',
        'inventory.read', 'putaway.read', 'putaway.execute', 'inbound.policy.write')
  AND (role.code IN ('PLATFORM_ADMIN', 'TENANT_ADMIN', 'WAREHOUSE_MANAGER') OR permission.code LIKE '%.read');

GRANT USAGE ON SCHEMA inventory, event TO warehouse_runtime;
GRANT USAGE ON SCHEMA config TO warehouse_runtime;
GRANT SELECT, INSERT ON config.operating_warehouse, config.receiving_policy TO warehouse_runtime;
GRANT UPDATE (company_id) ON config.operating_warehouse TO warehouse_runtime;
GRANT SELECT, INSERT, UPDATE ON config.location_profile TO warehouse_runtime;
GRANT SELECT, INSERT ON ALL TABLES IN SCHEMA inventory, event TO warehouse_runtime;
GRANT UPDATE (status, location_id, version) ON inventory.inventory_balance TO warehouse_runtime;
GRANT UPDATE (released_at) ON inventory.inventory_hold TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA config, inventory, event TO warehouse_runtime;
