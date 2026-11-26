CREATE SCHEMA quality;

CREATE TABLE quality.inspection_request (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    receipt_id bigint NOT NULL,
    receipt_line_id bigint NOT NULL,
    balance_id bigint NOT NULL,
    status varchar(8) NOT NULL CHECK (status IN ('OPEN','PASSED','FAILED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, balance_id),
    FOREIGN KEY (tenant_id, warehouse_id, receipt_id) REFERENCES inbound.receipt(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, receipt_line_id) REFERENCES inbound.receipt_line(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id)
);

CREATE TABLE quality.inspection_result (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    inspection_id bigint NOT NULL,
    outcome varchar(8) NOT NULL CHECK (outcome IN ('PASSED','FAILED')),
    notes varchar(500) NOT NULL CHECK (btrim(notes) <> ''),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, inspection_id),
    FOREIGN KEY (tenant_id, warehouse_id, inspection_id) REFERENCES quality.inspection_request(tenant_id, warehouse_id, id)
);

GRANT USAGE ON SCHEMA quality TO warehouse_runtime;
GRANT SELECT, INSERT ON ALL TABLES IN SCHEMA quality TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA quality TO warehouse_runtime;
GRANT UPDATE ON quality.inspection_request TO warehouse_runtime;
