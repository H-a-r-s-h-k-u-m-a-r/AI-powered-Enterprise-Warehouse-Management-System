CREATE TABLE inventory.count_plan (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    code varchar(80) NOT NULL CHECK (btrim(code) <> ''),
    kind varchar(8) NOT NULL CHECK (kind IN ('CYCLE','PHYSICAL')),
    scheduled_at timestamptz NOT NULL,
    opened_at timestamptz,
    closed_at timestamptz,
    item_id bigint,
    status varchar(10) NOT NULL CHECK (status IN ('SCHEDULED','OPEN','COMPLETED','CANCELLED')),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id,warehouse_id,code),
    CHECK (kind <> 'PHYSICAL' OR item_id IS NULL),
    FOREIGN KEY (tenant_id,item_id) REFERENCES master.item_master(tenant_id,id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id)
);

CREATE TABLE inventory.physical_session (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    plan_id bigint NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,plan_id),
    FOREIGN KEY (tenant_id, warehouse_id, plan_id) REFERENCES inventory.count_plan(tenant_id, warehouse_id, id)
);

CREATE TABLE inventory.count_location (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    plan_id bigint NOT NULL,
    location_id bigint NOT NULL,
    locked_at timestamptz,
    released_at timestamptz,
    UNIQUE (tenant_id,warehouse_id,plan_id,location_id),
    FOREIGN KEY (tenant_id, warehouse_id, plan_id) REFERENCES inventory.count_plan(tenant_id, warehouse_id, id),
    FOREIGN KEY (warehouse_id, location_id) REFERENCES facility.location_master(warehouse_id, id)
);

CREATE TABLE inventory.count_task (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    plan_id bigint NOT NULL,
    location_id bigint NOT NULL,
    balance_id bigint,
    balance_version bigint CHECK (balance_version>=0),
    expected_quantity numeric(24,6) NOT NULL CHECK (expected_quantity >= 0),
    counter_id bigint REFERENCES iam.user_profile(id),
    status varchar(10) NOT NULL CHECK (status IN ('OPEN','COUNTING','COUNTED','VARIANCE','APPROVED','CANCELLED')),
    attempt integer NOT NULL DEFAULT 1 CHECK (attempt>0),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE NULLS NOT DISTINCT (tenant_id,warehouse_id,plan_id,location_id,balance_id),
    CHECK ((balance_id IS NULL) = (balance_version IS NULL)),
    FOREIGN KEY (tenant_id,warehouse_id,plan_id,location_id)
        REFERENCES inventory.count_location(tenant_id,warehouse_id,plan_id,location_id),
    FOREIGN KEY (tenant_id, warehouse_id, balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id)
);

CREATE TABLE inventory.count_result (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    task_id bigint NOT NULL,
    attempt integer NOT NULL CHECK (attempt>0),
    counted_quantity numeric(24,6) NOT NULL CHECK (counted_quantity >= 0),
    correlation_id uuid NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id,warehouse_id,task_id,attempt),
    FOREIGN KEY (tenant_id, warehouse_id, task_id) REFERENCES inventory.count_task(tenant_id, warehouse_id, id)
);

CREATE TABLE inventory.count_variance (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    task_id bigint NOT NULL,
    result_id bigint NOT NULL,
    adjustment_id bigint,
    delta numeric(24,6) NOT NULL CHECK (delta <> 0),
    status varchar(10) NOT NULL CHECK (status IN ('OPEN','RECOUNT','APPROVED','CANCELLED')),
    reviewer_id bigint REFERENCES iam.user_profile(id),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,result_id),
    FOREIGN KEY (tenant_id, warehouse_id, task_id) REFERENCES inventory.count_task(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, result_id) REFERENCES inventory.count_result(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, adjustment_id) REFERENCES inventory.adjustment(tenant_id, warehouse_id, id)
);

CREATE UNIQUE INDEX active_count_location_idx ON inventory.count_location (tenant_id,warehouse_id,location_id)
   WHERE locked_at IS NOT NULL AND released_at IS NULL;
CREATE INDEX count_tasks_by_plan_idx ON inventory.count_task (tenant_id,warehouse_id,plan_id,status);
GRANT SELECT, INSERT ON inventory.count_plan, inventory.physical_session, inventory.count_location, inventory.count_task, inventory.count_result, inventory.count_variance TO warehouse_runtime;
GRANT USAGE ON SEQUENCE inventory.count_plan_id_seq, inventory.physical_session_id_seq, inventory.count_location_id_seq, inventory.count_task_id_seq, inventory.count_result_id_seq, inventory.count_variance_id_seq TO warehouse_runtime;
GRANT UPDATE ON inventory.count_plan, inventory.count_location, inventory.count_task, inventory.count_variance TO warehouse_runtime;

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
          AND NOT EXISTS (SELECT 1 FROM inventory.count_location c WHERE c.location_id=b.location_id AND c.locked_at IS NOT NULL AND c.released_at IS NULL)
          AND (NOT COALESCE(policy.restrict_expired,true) OR lot.expiration_date IS NULL
          OR lot.expiration_date>(now() AT TIME ZONE 'UTC')::date)) IS TRUE AS eligible,
      CASE WHEN hold.id IS NOT NULL THEN least(b.quantity, COALESCE(hold.held_quantity,b.quantity))
           WHEN b.status IN ('QUARANTINE','BLOCKED') THEN b.quantity ELSE 0 END AS held) state;
