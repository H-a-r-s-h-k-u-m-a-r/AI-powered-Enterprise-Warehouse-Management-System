CREATE TABLE inventory.movement_request (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    lpn_id bigint NOT NULL,
    source_location_id bigint NOT NULL,
    destination_location_id bigint NOT NULL,
    split_lpn_code varchar(80),
    status varchar(12) NOT NULL CHECK (status IN ('PLANNED','IN_PROGRESS','CONFIRMED','CANCELLED','EXCEPTION')),
    assigned_actor_id bigint REFERENCES iam.user_profile(id),
    notes varchar(500),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    CHECK (source_location_id <> destination_location_id),
    FOREIGN KEY (tenant_id, warehouse_id, lpn_id) REFERENCES inventory.inventory_lpn(tenant_id, warehouse_id, id),
    FOREIGN KEY (warehouse_id, source_location_id) REFERENCES facility.location_master(warehouse_id, id),
    FOREIGN KEY (warehouse_id, destination_location_id) REFERENCES facility.location_master(warehouse_id, id)
);

CREATE TABLE inventory.movement_line (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    movement_id bigint NOT NULL,
    balance_id bigint NOT NULL,
    balance_version bigint NOT NULL CHECK (balance_version >= 0),
    destination_location_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity > 0),
    reserved_weight_g numeric(30,6) CHECK (reserved_weight_g > 0),
    reserved_volume_mm3 numeric(38,6) CHECK (reserved_volume_mm3 > 0),
    active boolean NOT NULL DEFAULT true,
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id,warehouse_id,movement_id,balance_id),
    FOREIGN KEY (tenant_id, warehouse_id, movement_id) REFERENCES inventory.movement_request(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id),
    FOREIGN KEY (warehouse_id, destination_location_id) REFERENCES facility.location_master(warehouse_id, id)
);

CREATE TABLE inventory.movement_serial (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    movement_line_id bigint NOT NULL,
    code varchar(80) NOT NULL,
    UNIQUE (tenant_id,warehouse_id,movement_line_id,code),
    FOREIGN KEY (tenant_id, warehouse_id, movement_line_id) REFERENCES inventory.movement_line(tenant_id, warehouse_id, id)
);

CREATE TABLE inventory.movement_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    movement_id bigint NOT NULL,
    status varchar(12) NOT NULL CHECK (status IN ('PLANNED','IN_PROGRESS','CONFIRMED','CANCELLED','EXCEPTION')),
    correlation_id uuid NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, warehouse_id, movement_id) REFERENCES inventory.movement_request(tenant_id, warehouse_id, id)
);

CREATE TABLE inventory.transfer_request (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    destination_warehouse_id bigint NOT NULL,
    destination_company_id bigint NOT NULL,
    item_id bigint NOT NULL,
    external_reference varchar(100) NOT NULL CHECK (btrim(external_reference) <> ''),
    quantity numeric(24,6) NOT NULL CHECK (quantity > 0),
    status varchar(8) NOT NULL CHECK (status IN ('DRAFT','CANCELLED')),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,external_reference),
    CHECK (warehouse_id <> destination_warehouse_id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id),
    FOREIGN KEY (tenant_id,item_id) REFERENCES master.item_master(tenant_id,id),
    FOREIGN KEY (destination_company_id,tenant_id) REFERENCES tenant.company_master(id,tenant_id),
    FOREIGN KEY (destination_warehouse_id,destination_company_id) REFERENCES facility.warehouse_master(id,company_id)
);

CREATE UNIQUE INDEX inventory_active_move_balance_idx ON inventory.movement_line (tenant_id,warehouse_id,balance_id) WHERE active;
CREATE INDEX inventory_move_capacity_idx ON inventory.movement_line (tenant_id,warehouse_id,destination_location_id) WHERE active;
CREATE UNIQUE INDEX inventory_reserved_split_code_idx ON inventory.movement_request (tenant_id,warehouse_id,split_lpn_code)
    WHERE status IN ('PLANNED','IN_PROGRESS') AND split_lpn_code IS NOT NULL;
GRANT SELECT, INSERT ON inventory.movement_request, inventory.movement_line, inventory.movement_serial, inventory.movement_history, inventory.transfer_request TO warehouse_runtime;
GRANT USAGE ON SEQUENCE inventory.movement_request_id_seq, inventory.movement_line_id_seq, inventory.movement_serial_id_seq, inventory.movement_history_id_seq, inventory.transfer_request_id_seq TO warehouse_runtime;
GRANT UPDATE ON inventory.movement_request, inventory.transfer_request TO warehouse_runtime;
GRANT UPDATE (active) ON inventory.movement_line TO warehouse_runtime;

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
          AND assignment.status='ACTIVE'
          AND NOT EXISTS (SELECT 1 FROM inventory.movement_line m WHERE m.balance_id=b.id AND m.active)
          AND (NOT COALESCE(policy.restrict_expired,true) OR lot.expiration_date IS NULL
          OR lot.expiration_date>(now() AT TIME ZONE 'UTC')::date)) IS TRUE AS eligible,
      CASE WHEN hold.id IS NOT NULL THEN least(b.quantity, COALESCE(hold.held_quantity,b.quantity))
           WHEN b.status IN ('QUARANTINE','BLOCKED') THEN b.quantity ELSE 0 END AS held) state;
