ALTER TABLE inventory.inventory_hold ADD CONSTRAINT inventory_hold_scope_identity UNIQUE (tenant_id,warehouse_id,id);
ALTER TABLE inventory.inventory_hold DROP CONSTRAINT inventory_hold_reason_check;
ALTER TABLE inventory.inventory_hold ADD CONSTRAINT stock_hold_reason CHECK (reason IN ('INSPECTION','DAMAGE','INSPECTION_FAILED','MANUAL'));
ALTER TABLE inventory.inventory_hold ADD COLUMN held_quantity numeric(24,6) CHECK (held_quantity > 0);
ALTER TABLE inventory.inventory_hold ADD COLUMN reason_code_id bigint;
ALTER TABLE inventory.inventory_hold ADD COLUMN justification varchar(500);
ALTER TABLE inventory.inventory_hold ADD COLUMN released_by bigint REFERENCES iam.user_profile(id);
ALTER TABLE inventory.inventory_hold ADD COLUMN version bigint NOT NULL DEFAULT 0 CHECK (version >= 0);
ALTER TABLE inventory.inventory_hold ADD FOREIGN KEY (tenant_id,reason_code_id) REFERENCES master.reason_code(tenant_id,id);
ALTER TABLE inventory.inventory_hold ADD CHECK (reason <> 'MANUAL' OR
    (held_quantity IS NOT NULL AND reason_code_id IS NOT NULL AND btrim(justification) <> ''));
GRANT UPDATE (version,released_by) ON inventory.inventory_hold TO warehouse_runtime;

CREATE TABLE inventory.hold_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    hold_id bigint NOT NULL,
    action varchar(8) NOT NULL CHECK (action IN ('HOLD','RELEASE')),
    quantity numeric(24,6) NOT NULL CHECK (quantity > 0),
    correlation_id uuid NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, warehouse_id, hold_id) REFERENCES inventory.inventory_hold(tenant_id, warehouse_id, id)
);

CREATE TABLE inventory.adjustment (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    reason_code_id bigint NOT NULL,
    justification varchar(500) NOT NULL CHECK (btrim(justification) <> ''),
    status varchar(10) NOT NULL CHECK (status IN ('PENDING','APPROVED','EXECUTED','REJECTED')),
    approval_required boolean NOT NULL,
    approver_id bigint REFERENCES iam.user_profile(id),
    executed_at timestamptz,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    CHECK (approver_id IS NULL OR approver_id <> actor_id),
    CHECK ((status = 'EXECUTED') = (executed_at IS NOT NULL)),
    CHECK (NOT approval_required OR status NOT IN ('APPROVED','EXECUTED') OR approver_id IS NOT NULL),
    FOREIGN KEY (tenant_id, reason_code_id) REFERENCES master.reason_code(tenant_id,id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id)
);

CREATE TABLE inventory.adjustment_line (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    adjustment_id bigint NOT NULL,
    balance_id bigint NOT NULL,
    item_id bigint NOT NULL,
    location_id bigint NOT NULL,
    lpn_id bigint NOT NULL,
    lot_id bigint,
    balance_version bigint NOT NULL CHECK (balance_version >= 0),
    requested_delta numeric(24,6) NOT NULL CHECK (requested_delta <> 0),
    prior_quantity numeric(24,6) NOT NULL CHECK (prior_quantity >= 0),
    execution_delta numeric(24,6),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id,warehouse_id,adjustment_id,balance_id),
    FOREIGN KEY (tenant_id, warehouse_id, adjustment_id) REFERENCES inventory.adjustment(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, lpn_id) REFERENCES inventory.inventory_lpn(tenant_id, warehouse_id, id),
    FOREIGN KEY (warehouse_id, location_id) REFERENCES facility.location_master(warehouse_id, id),
    FOREIGN KEY (tenant_id,item_id) REFERENCES master.item_master(tenant_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,item_id,lot_id) REFERENCES inventory.inventory_lot(tenant_id,warehouse_id,item_id,id)
);

CREATE TABLE inventory.adjustment_serial (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    adjustment_line_id bigint NOT NULL,
    code varchar(80) NOT NULL,
    UNIQUE (tenant_id,warehouse_id,adjustment_line_id,code),
    FOREIGN KEY (tenant_id, warehouse_id, adjustment_line_id) REFERENCES inventory.adjustment_line(tenant_id, warehouse_id, id)
);

GRANT SELECT, INSERT ON inventory.hold_history, inventory.adjustment, inventory.adjustment_line, inventory.adjustment_serial TO warehouse_runtime;
GRANT USAGE ON SEQUENCE inventory.hold_history_id_seq, inventory.adjustment_id_seq, inventory.adjustment_line_id_seq, inventory.adjustment_serial_id_seq TO warehouse_runtime;
GRANT UPDATE ON inventory.adjustment, inventory.adjustment_line TO warehouse_runtime;
CREATE INDEX adjustment_status_idx ON inventory.adjustment (tenant_id,warehouse_id,status,created_at);

CREATE OR REPLACE VIEW inventory.position AS
SELECT b.*, d.item_id, d.lpn_id, d.lot_id, d.created_at AS received_at, i.code AS item_code, i.base_uom,
       lpn.code AS lpn_code, lot.code AS lot_code, lot.expiration_date, loc.code AS location_code, profile.kind AS location_kind,
       CASE WHEN state.eligible THEN greatest(b.quantity - commitments.quantity - state.held, 0) ELSE 0 END AS allocatable_quantity,
       commitments.quantity AS reserved_quantity, state.held AS held_quantity,
       hold.id AS hold_id, hold.reason AS hold_reason, state.eligible
  FROM inventory.inventory_balance b JOIN inventory.lpn_detail d ON d.id=b.detail_id
  JOIN inventory.inventory_lpn lpn ON lpn.id=d.lpn_id
  JOIN master.item_master i ON i.id=d.item_id
  JOIN facility.location_master loc ON loc.id=b.location_id
  JOIN inventory.inventory_status_definition s ON s.code=b.status
  LEFT JOIN inventory.inventory_lot lot ON lot.id=d.lot_id
  LEFT JOIN config.location_profile profile ON profile.location_id=b.location_id
  LEFT JOIN master.item_warehouse assignment ON assignment.item_id=d.item_id
   AND assignment.tenant_id=b.tenant_id AND assignment.warehouse_id=b.warehouse_id
  LEFT JOIN inventory.inventory_hold hold ON hold.balance_id=b.id AND hold.released_at IS NULL
  LEFT JOIN LATERAL (SELECT restrict_expired FROM inventory.inventory_policy p WHERE p.tenant_id=b.tenant_id
      AND p.warehouse_id=b.warehouse_id ORDER BY revision DESC LIMIT 1) policy ON true
  CROSS JOIN LATERAL (SELECT COALESCE(sum(remaining_quantity),0) AS quantity FROM inventory.reservation r
      WHERE r.tenant_id=b.tenant_id AND r.warehouse_id=b.warehouse_id AND r.balance_id=b.id
        AND r.status='ACTIVE' AND r.expires_at>statement_timestamp()) commitments
  CROSS JOIN LATERAL (SELECT
      (s.allocatable AND profile.kind='STORAGE' AND profile.status='ACTIVE' AND i.status='ACTIVE'
          AND assignment.status='ACTIVE' AND (NOT COALESCE(policy.restrict_expired,true) OR lot.expiration_date IS NULL
          OR lot.expiration_date>(now() AT TIME ZONE 'UTC')::date)) IS TRUE AS eligible,
      CASE WHEN hold.id IS NOT NULL THEN least(b.quantity, COALESCE(hold.held_quantity,b.quantity))
           WHEN b.status IN ('QUARANTINE','BLOCKED') THEN b.quantity ELSE 0 END AS held) state;
