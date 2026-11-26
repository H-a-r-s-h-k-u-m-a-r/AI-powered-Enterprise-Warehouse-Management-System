CREATE TABLE inventory.stock_snapshot (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    control_reference varchar(100) NOT NULL CHECK (btrim(control_reference)<>''),
    captured_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    ledger_watermark bigint NOT NULL CHECK (ledger_watermark>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,control_reference),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE inventory.snapshot_line (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    snapshot_id bigint NOT NULL,
    item_id bigint NOT NULL,
    item_code varchar(80) NOT NULL,
    base_uom varchar(16) NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    UNIQUE (tenant_id,warehouse_id,snapshot_id,item_id),
    FOREIGN KEY (tenant_id,warehouse_id,snapshot_id) REFERENCES inventory.stock_snapshot(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,item_id) REFERENCES master.item_master(tenant_id,id)
);

CREATE TABLE inventory.reconciliation_session (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    snapshot_id bigint NOT NULL,
    source_system varchar(60) NOT NULL CHECK (btrim(source_system)<>''),
    control_reference varchar(100) NOT NULL CHECK (btrim(control_reference)<>''),
    observed_at timestamptz NOT NULL,
    status varchar(8) NOT NULL CHECK (status IN ('MATCHED','REVIEW','RESOLVED')),
    review_note varchar(500) CHECK (btrim(review_note)<>''),
    reviewer_id bigint REFERENCES iam.user_profile(id),
    reviewed_at timestamptz,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((status='RESOLVED')=(review_note IS NOT NULL AND reviewer_id IS NOT NULL AND reviewed_at IS NOT NULL)),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,source_system,control_reference),
    FOREIGN KEY (tenant_id,warehouse_id,snapshot_id) REFERENCES inventory.stock_snapshot(tenant_id,warehouse_id,id)
);

CREATE TABLE inventory.external_snapshot_line (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    session_id bigint NOT NULL,
    row_number int NOT NULL CHECK (row_number>0),
    item_reference varchar(100) NOT NULL CHECK (btrim(item_reference)<>''),
    uom varchar(16) NOT NULL CHECK (btrim(uom)<>''),
    reported_quantity numeric(24,6) NOT NULL CHECK (reported_quantity>=0),
    item_id bigint,
    base_quantity numeric(24,6) CHECK (base_quantity>=0),
    mapping_status varchar(16) NOT NULL CHECK (mapping_status IN ('MAPPED','INVALID_MAPPING','INVALID_UOM')),
    CHECK ((item_id IS NULL)=(mapping_status='INVALID_MAPPING')),
    CHECK ((base_quantity IS NOT NULL)=(mapping_status='MAPPED')),
    UNIQUE (tenant_id,warehouse_id,session_id,row_number),
    UNIQUE (tenant_id,warehouse_id,session_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,session_id) REFERENCES inventory.reconciliation_session(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,item_id) REFERENCES master.item_master(tenant_id,id)
);

CREATE TABLE inventory.reconciliation_detail (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    session_id bigint NOT NULL,
    input_line_id bigint,
    item_id bigint,
    kind varchar(24) NOT NULL CHECK (kind IN ('MISSING_EXTERNAL','MISSING_WMS','QUANTITY_DIFFERENCE','DUPLICATE_EXTERNAL',
        'INVALID_MAPPING','INVALID_UOM','TIMING_DIFFERENCE','PENDING_CONFIRMATION','UNEXPLAINED')),
    wms_quantity numeric(24,6),
    external_quantity numeric(24,6),
    expected_external_quantity numeric(24,6),
    observed_delta numeric(24,6),
    description varchar(240) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id,session_id) REFERENCES inventory.reconciliation_session(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,session_id,input_line_id) REFERENCES inventory.external_snapshot_line(tenant_id,warehouse_id,session_id,id),
    FOREIGN KEY (tenant_id,item_id) REFERENCES master.item_master(tenant_id,id)
);

CREATE UNIQUE INDEX inventory_scoped_transaction_idx ON inventory.inventory_transaction (tenant_id,warehouse_id,id);

CREATE TABLE inventory.reconciliation_evidence (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    session_id bigint NOT NULL,
    item_id bigint NOT NULL,
    transaction_id bigint,
    receipt_id bigint,
    stock_delta numeric(24,6),
    occurred_at timestamptz NOT NULL,
    correlation_id uuid NOT NULL,
    CHECK ((transaction_id IS NOT NULL AND receipt_id IS NULL AND stock_delta IS NOT NULL)
        OR (transaction_id IS NULL AND receipt_id IS NOT NULL AND stock_delta IS NULL)),
    UNIQUE (session_id,transaction_id),
    UNIQUE (session_id,receipt_id,item_id),
    FOREIGN KEY (tenant_id,warehouse_id,session_id) REFERENCES inventory.reconciliation_session(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,transaction_id) REFERENCES inventory.inventory_transaction(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,receipt_id) REFERENCES inbound.receipt(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,item_id) REFERENCES master.item_master(tenant_id,id)
);

CREATE INDEX inventory_reconciliation_detail_session_idx ON inventory.reconciliation_detail (tenant_id,warehouse_id,session_id);
CREATE INDEX inventory_reconciliation_evidence_session_idx ON inventory.reconciliation_evidence (tenant_id,warehouse_id,session_id,item_id);
CREATE INDEX inventory_ledger_time_idx ON inventory.inventory_transaction (tenant_id,warehouse_id,created_at,id);
GRANT SELECT, INSERT ON inventory.stock_snapshot, inventory.snapshot_line, inventory.reconciliation_session,
    inventory.external_snapshot_line, inventory.reconciliation_detail, inventory.reconciliation_evidence TO warehouse_runtime;
GRANT UPDATE (status, review_note, reviewer_id, reviewed_at, version) ON inventory.reconciliation_session TO warehouse_runtime;
GRANT USAGE ON SEQUENCE inventory.stock_snapshot_id_seq, inventory.snapshot_line_id_seq,
    inventory.reconciliation_session_id_seq, inventory.external_snapshot_line_id_seq,
    inventory.reconciliation_detail_id_seq, inventory.reconciliation_evidence_id_seq TO warehouse_runtime;

CREATE VIEW inventory.aging_position AS
SELECT p.*, state.age_days,
    CASE WHEN state.age_days < COALESCE(policy.age_young_days,30) THEN 'RECENT'
         WHEN state.age_days < COALESCE(policy.age_old_days,90) THEN 'AGING' ELSE 'OLD' END AS age_bucket,
    CASE WHEN p.expiration_date IS NULL THEN 'NO_EXPIRY'
         WHEN p.expiration_date <= state.today THEN 'EXPIRED'
         WHEN p.expiration_date <= state.today + COALESCE(policy.near_expiry_days,30) THEN 'NEAR_EXPIRY'
         ELSE 'CURRENT' END AS expiry_status
  FROM inventory.position p
  LEFT JOIN LATERAL (SELECT i.* FROM inventory.inventory_policy i WHERE i.tenant_id=p.tenant_id
      AND i.warehouse_id=p.warehouse_id ORDER BY revision DESC LIMIT 1) policy ON true
  CROSS JOIN LATERAL (SELECT (statement_timestamp() AT TIME ZONE 'UTC')::date AS today,
       greatest((statement_timestamp() AT TIME ZONE 'UTC')::date - (p.received_at AT TIME ZONE 'UTC')::date,0) AS age_days) state
  WHERE p.quantity>0;

CREATE VIEW inventory.expiry_alert AS
SELECT * FROM inventory.aging_position WHERE expiry_status IN ('NEAR_EXPIRY','EXPIRED');

GRANT SELECT ON inventory.aging_position, inventory.expiry_alert TO warehouse_runtime;
