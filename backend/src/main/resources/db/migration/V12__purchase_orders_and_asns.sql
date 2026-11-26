CREATE SCHEMA inbound;

CREATE TABLE inbound.purchase_order (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    code varchar(80) NOT NULL CHECK (btrim(code) <> ''),
    external_id varchar(120),
    supplier_id bigint NOT NULL,
    expected_date date NOT NULL,
    tolerance_percent numeric(7,4) CHECK (tolerance_percent BETWEEN 0 AND 100),
    status varchar(10) NOT NULL CHECK (status IN ('OPEN', 'PARTIAL', 'RECEIVED', 'CANCELLED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, code),
    UNIQUE (tenant_id, warehouse_id, external_id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id),
    FOREIGN KEY (tenant_id, supplier_id) REFERENCES master.supplier_master(tenant_id, id)
);

CREATE TABLE inbound.purchase_order_line (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    purchase_order_id bigint NOT NULL,
    line_number integer NOT NULL CHECK (line_number > 0),
    item_id bigint NOT NULL,
    uom varchar(16) NOT NULL,
    ordered_quantity numeric(24,6) NOT NULL CHECK (ordered_quantity > 0),
    conversion numeric(24,6) NOT NULL CHECK (conversion > 0),
    ordered_base numeric(24,6) NOT NULL CHECK (ordered_base > 0),
    received_base numeric(24,6) NOT NULL DEFAULT 0 CHECK (received_base >= 0),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, purchase_order_id, line_number),
    UNIQUE (tenant_id, warehouse_id, purchase_order_id, id),
    UNIQUE (tenant_id, warehouse_id, purchase_order_id, id, item_id),
    FOREIGN KEY (tenant_id, warehouse_id, purchase_order_id) REFERENCES inbound.purchase_order(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES master.item_master(tenant_id, id)
);

CREATE TABLE inbound.purchase_order_schedule (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    purchase_order_line_id bigint NOT NULL,
    delivery_date date NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity > 0),
    UNIQUE (tenant_id, warehouse_id, purchase_order_line_id, delivery_date),
    FOREIGN KEY (tenant_id, warehouse_id, purchase_order_line_id) REFERENCES inbound.purchase_order_line(tenant_id, warehouse_id, id)
);

CREATE TABLE inbound.asn (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    purchase_order_id bigint NOT NULL,
    code varchar(80) NOT NULL CHECK (btrim(code) <> ''),
    external_id varchar(120),
    shipment_reference varchar(100) NOT NULL CHECK (btrim(shipment_reference) <> ''),
    expected_date date NOT NULL,
    status varchar(10) NOT NULL CHECK (status IN ('OPEN', 'PARTIAL', 'RECEIVED', 'CANCELLED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, purchase_order_id, id),
    UNIQUE (tenant_id, warehouse_id, code),
    UNIQUE (tenant_id, warehouse_id, external_id),
    FOREIGN KEY (tenant_id, warehouse_id, purchase_order_id) REFERENCES inbound.purchase_order(tenant_id, warehouse_id, id)
);

CREATE TABLE inbound.asn_pallet (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    asn_id bigint NOT NULL,
    code varchar(80) NOT NULL CHECK (btrim(code) <> ''),
    UNIQUE (tenant_id, warehouse_id, asn_id, id),
    UNIQUE (tenant_id, warehouse_id, asn_id, code),
    FOREIGN KEY (tenant_id, warehouse_id, asn_id) REFERENCES inbound.asn(tenant_id, warehouse_id, id)
);

CREATE TABLE inbound.asn_carton (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    asn_id bigint NOT NULL,
    pallet_id bigint,
    code varchar(80) NOT NULL CHECK (btrim(code) <> ''),
    UNIQUE (tenant_id, warehouse_id, asn_id, id),
    UNIQUE (tenant_id, warehouse_id, asn_id, code),
    FOREIGN KEY (tenant_id, warehouse_id, asn_id) REFERENCES inbound.asn(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, asn_id, pallet_id)
        REFERENCES inbound.asn_pallet(tenant_id, warehouse_id, asn_id, id)
);

CREATE TABLE inbound.asn_line (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    asn_id bigint NOT NULL,
    purchase_order_id bigint NOT NULL,
    purchase_order_line_id bigint NOT NULL,
    line_number integer NOT NULL CHECK (line_number > 0),
    item_id bigint NOT NULL,
    carton_id bigint,
    pallet_id bigint,
    uom varchar(16) NOT NULL,
    expected_quantity numeric(24,6) NOT NULL CHECK (expected_quantity > 0),
    conversion numeric(24,6) NOT NULL CHECK (conversion > 0),
    expected_base numeric(24,6) NOT NULL CHECK (expected_base > 0),
    received_base numeric(24,6) NOT NULL DEFAULT 0 CHECK (received_base >= 0),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, asn_id, line_number),
    UNIQUE (tenant_id, warehouse_id, asn_id, purchase_order_line_id, id),
    CHECK (carton_id IS NULL OR pallet_id IS NULL),
    FOREIGN KEY (tenant_id, warehouse_id, purchase_order_id, asn_id)
        REFERENCES inbound.asn(tenant_id, warehouse_id, purchase_order_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, purchase_order_id, purchase_order_line_id, item_id)
        REFERENCES inbound.purchase_order_line(tenant_id, warehouse_id, purchase_order_id, id, item_id),
    FOREIGN KEY (tenant_id, warehouse_id, asn_id, carton_id)
        REFERENCES inbound.asn_carton(tenant_id, warehouse_id, asn_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, asn_id, pallet_id)
        REFERENCES inbound.asn_pallet(tenant_id, warehouse_id, asn_id, id)
);

CREATE INDEX purchase_order_status_idx ON inbound.purchase_order (tenant_id, warehouse_id, status, expected_date);
CREATE INDEX asn_by_order_idx ON inbound.asn (tenant_id, warehouse_id, purchase_order_id);
CREATE INDEX asn_line_by_order_line_idx ON inbound.asn_line (tenant_id, warehouse_id, purchase_order_line_id);
GRANT USAGE ON SCHEMA inbound TO warehouse_runtime;
GRANT SELECT, INSERT ON ALL TABLES IN SCHEMA inbound TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA inbound TO warehouse_runtime;
GRANT UPDATE ON inbound.purchase_order, inbound.purchase_order_line, inbound.asn, inbound.asn_line TO warehouse_runtime;
