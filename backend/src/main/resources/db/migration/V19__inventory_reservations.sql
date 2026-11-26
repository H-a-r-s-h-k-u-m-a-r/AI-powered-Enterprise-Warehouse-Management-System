CREATE TABLE inventory.demand_reference (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    item_id bigint NOT NULL,
    source varchar(16) NOT NULL CHECK (source IN ('INTERNAL','EXTERNAL','FULFILLMENT')),
    business_reference varchar(120) NOT NULL CHECK (btrim(business_reference) <> ''),
    requested_quantity numeric(24,6) NOT NULL CHECK (requested_quantity > 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, source, business_reference, item_id),
    UNIQUE (tenant_id, warehouse_id, item_id, id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES master.item_master(tenant_id, id)
);

CREATE TABLE inventory.reservation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    demand_id bigint NOT NULL,
    balance_id bigint NOT NULL,
    item_id bigint NOT NULL,
    reserved_quantity numeric(24,6) NOT NULL CHECK (reserved_quantity > 0),
    remaining_quantity numeric(24,6) NOT NULL CHECK (remaining_quantity >= 0),
    consumed_quantity numeric(24,6) NOT NULL DEFAULT 0 CHECK (consumed_quantity >= 0),
    expires_at timestamptz NOT NULL,
    status varchar(10) NOT NULL CHECK (status IN ('ACTIVE','CONSUMED','CANCELLED','RELEASED','EXPIRED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    CHECK (remaining_quantity + consumed_quantity <= reserved_quantity),
    CHECK ((status = 'ACTIVE') = (remaining_quantity > 0)),
    FOREIGN KEY (tenant_id, warehouse_id, item_id, demand_id)
        REFERENCES inventory.demand_reference(tenant_id, warehouse_id, item_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id)
);

CREATE TABLE inventory.reservation_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    reservation_id bigint NOT NULL,
    action varchar(12) NOT NULL CHECK (action IN ('RESERVE','CONSUME','CANCEL','RELEASE','EXPIRE')),
    quantity numeric(24,6) NOT NULL CHECK (quantity > 0),
    correlation_id uuid NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, warehouse_id, reservation_id) REFERENCES inventory.reservation(tenant_id, warehouse_id, id)
);

CREATE INDEX live_reservations_by_balance_idx ON inventory.reservation (tenant_id,warehouse_id,balance_id,expires_at)
    WHERE status = 'ACTIVE';
CREATE INDEX reservations_by_demand_idx ON inventory.reservation (tenant_id,warehouse_id,demand_id);
GRANT SELECT, INSERT ON inventory.demand_reference, inventory.reservation, inventory.reservation_history TO warehouse_runtime;
GRANT USAGE ON SEQUENCE inventory.demand_reference_id_seq, inventory.reservation_id_seq, inventory.reservation_history_id_seq TO warehouse_runtime;
GRANT UPDATE ON inventory.reservation TO warehouse_runtime;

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
      CASE WHEN hold.id IS NOT NULL OR b.status IN ('QUARANTINE','BLOCKED') THEN b.quantity ELSE 0 END AS held) state;
