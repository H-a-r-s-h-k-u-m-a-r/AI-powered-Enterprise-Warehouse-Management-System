ALTER TABLE config.receiving_policy ADD CONSTRAINT receiving_policy_scope_identity UNIQUE (tenant_id, warehouse_id, id);

CREATE TABLE inbound.receipt (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    purchase_order_id bigint NOT NULL,
    asn_id bigint,
    shipment_id bigint,
    receiving_location_id bigint NOT NULL,
    policy_id bigint NOT NULL REFERENCES config.receiving_policy(id),
    code varchar(80) NOT NULL CHECK (btrim(code) <> ''),
    status varchar(10) NOT NULL CHECK (status IN ('OPEN','PARTIAL','COMPLETED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, code),
    UNIQUE (tenant_id, warehouse_id, purchase_order_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, purchase_order_id) REFERENCES inbound.purchase_order(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, shipment_id) REFERENCES inbound.inbound_shipment(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, purchase_order_id, asn_id)
        REFERENCES inbound.asn(tenant_id, warehouse_id, purchase_order_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, policy_id)
        REFERENCES config.receiving_policy(tenant_id, warehouse_id, id),
    FOREIGN KEY (warehouse_id, receiving_location_id) REFERENCES facility.location_master(warehouse_id, id)
);

CREATE TABLE inbound.receipt_lpn (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    receipt_id bigint NOT NULL,
    lpn_id bigint NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, lpn_id),
    UNIQUE (tenant_id, warehouse_id, receipt_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, receipt_id) REFERENCES inbound.receipt(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, lpn_id) REFERENCES inventory.inventory_lpn(tenant_id, warehouse_id, id)
);

CREATE TABLE inbound.receipt_line (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    receipt_id bigint NOT NULL,
    receipt_lpn_id bigint NOT NULL,
    purchase_order_id bigint NOT NULL,
    purchase_order_line_id bigint NOT NULL,
    asn_line_id bigint,
    asn_id bigint,
    item_id bigint NOT NULL,
    balance_id bigint NOT NULL,
    scanned_code varchar(80) NOT NULL,
    uom varchar(16) NOT NULL,
    input_quantity numeric(24,6) NOT NULL CHECK (input_quantity > 0),
    base_quantity numeric(24,6) NOT NULL CHECK (base_quantity > 0),
    disposition varchar(12) NOT NULL CHECK (disposition IN ('AVAILABLE','QUARANTINE','BLOCKED')),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, balance_id),
    CHECK ((asn_id IS NULL) = (asn_line_id IS NULL)),
    FOREIGN KEY (tenant_id, warehouse_id, purchase_order_id, receipt_id)
        REFERENCES inbound.receipt(tenant_id, warehouse_id, purchase_order_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, receipt_id, receipt_lpn_id)
        REFERENCES inbound.receipt_lpn(tenant_id, warehouse_id, receipt_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, purchase_order_id, purchase_order_line_id, item_id)
        REFERENCES inbound.purchase_order_line(tenant_id, warehouse_id, purchase_order_id, id, item_id),
    FOREIGN KEY (tenant_id, warehouse_id, asn_id, purchase_order_line_id, asn_line_id)
        REFERENCES inbound.asn_line(tenant_id, warehouse_id, asn_id, purchase_order_line_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id)
);

CREATE TABLE inbound.receipt_exception (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    receipt_id bigint NOT NULL,
    receipt_line_id bigint,
    kind varchar(24) NOT NULL CHECK (kind IN ('UNDER_RECEIPT','OVER_RECEIPT','DAMAGE','INSPECTION_FAILED')),
    detail varchar(400) NOT NULL CHECK (btrim(detail) <> ''),
    status varchar(8) NOT NULL CHECK (status IN ('OPEN','RESOLVED')),
    reason_code_id bigint,
    resolution varchar(500),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, warehouse_id, receipt_id) REFERENCES inbound.receipt(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, receipt_line_id) REFERENCES inbound.receipt_line(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, reason_code_id) REFERENCES master.reason_code(tenant_id, id),
    CHECK ((status = 'RESOLVED') = (resolution IS NOT NULL))
);

CREATE TABLE inbound.receipt_confirmation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    receipt_id bigint NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, receipt_id),
    FOREIGN KEY (tenant_id, warehouse_id, receipt_id) REFERENCES inbound.receipt(tenant_id, warehouse_id, id)
);

CREATE TABLE inbound.receipt_status_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    receipt_id bigint NOT NULL,
    status varchar(10) NOT NULL CHECK (status IN ('OPEN','PARTIAL','COMPLETED')),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, warehouse_id, receipt_id) REFERENCES inbound.receipt(tenant_id, warehouse_id, id)
);

CREATE INDEX receipt_reference_idx ON inbound.receipt (tenant_id, warehouse_id, purchase_order_id, asn_id);
CREATE INDEX receipt_lines_by_receipt_idx ON inbound.receipt_line (tenant_id, warehouse_id, receipt_id);
CREATE INDEX receipt_exception_status_idx ON inbound.receipt_exception (tenant_id, warehouse_id, status);
GRANT SELECT, INSERT ON inbound.receipt, inbound.receipt_line, inbound.receipt_lpn, inbound.receipt_exception,
    inbound.receipt_confirmation, inbound.receipt_status_history TO warehouse_runtime;
GRANT UPDATE ON inbound.receipt, inbound.receipt_exception TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA inbound TO warehouse_runtime;
