CREATE TABLE inventory.inventory_status_definition (
    code varchar(12) PRIMARY KEY,
    name varchar(80) NOT NULL,
    allocatable boolean NOT NULL
);

INSERT INTO inventory.inventory_status_definition VALUES
    ('AVAILABLE', 'Available stock', true),
    ('QUARANTINE', 'Pending inspection', false),
    ('BLOCKED', 'Blocked stock', false);

ALTER TABLE inventory.inventory_balance ALTER COLUMN quantity SET DEFAULT 0;
ALTER TABLE inventory.inventory_balance DROP CONSTRAINT inventory_balance_quantity_check;
ALTER TABLE inventory.inventory_balance ADD CONSTRAINT inventory_nonnegative_balance CHECK (quantity >= 0);
ALTER TABLE inventory.inventory_balance ADD FOREIGN KEY (status) REFERENCES inventory.inventory_status_definition(code);
ALTER TABLE inventory.inventory_serial ADD COLUMN status varchar(8) NOT NULL DEFAULT 'STOCK'
    CHECK (status IN ('STOCK','REMOVED'));

ALTER TABLE inventory.inventory_transaction DROP CONSTRAINT inventory_transaction_action_check;
ALTER TABLE inventory.inventory_transaction DROP CONSTRAINT inventory_transaction_check;
ALTER TABLE inventory.inventory_transaction ALTER COLUMN action TYPE varchar(12);
ALTER TABLE inventory.inventory_transaction ADD COLUMN stock_delta numeric(24,6);
ALTER TABLE inventory.inventory_transaction ADD COLUMN prior_quantity numeric(24,6);
ALTER TABLE inventory.inventory_transaction ADD COLUMN after_quantity numeric(24,6);
ALTER TABLE inventory.inventory_transaction ADD COLUMN reference_type varchar(32);
ALTER TABLE inventory.inventory_transaction ADD COLUMN reference_id bigint CHECK (reference_id > 0);
ALTER TABLE inventory.inventory_transaction ADD COLUMN peer_balance_id bigint;
ALTER TABLE inventory.inventory_transaction ADD FOREIGN KEY (tenant_id, warehouse_id, peer_balance_id)
    REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id);
ALTER TABLE inventory.inventory_transaction ADD FOREIGN KEY (from_status) REFERENCES inventory.inventory_status_definition(code);
ALTER TABLE inventory.inventory_transaction ADD FOREIGN KEY (to_status) REFERENCES inventory.inventory_status_definition(code);

UPDATE inventory.inventory_transaction SET
    stock_delta = CASE WHEN action = 'RECEIVE' THEN quantity ELSE 0 END,
    prior_quantity = CASE WHEN action = 'RECEIVE' THEN 0 ELSE quantity END,
    after_quantity = quantity;

ALTER TABLE inventory.inventory_transaction
    ALTER COLUMN stock_delta SET NOT NULL,
    ALTER COLUMN prior_quantity SET NOT NULL,
    ALTER COLUMN after_quantity SET NOT NULL,
    ADD CONSTRAINT inventory_ledger_quantities CHECK (prior_quantity >= 0 AND after_quantity >= 0
        AND after_quantity = prior_quantity + stock_delta
        AND (stock_delta = 0 OR abs(stock_delta) = quantity)),
    ADD CONSTRAINT inventory_ledger_action CHECK (
        (action = 'RECEIVE' AND from_location_id IS NULL AND from_status IS NULL AND stock_delta > 0 AND prior_quantity = 0)
        OR (action = 'MOVE' AND from_location_id <> to_location_id AND from_status = to_status
            AND from_location_id IS NOT NULL AND from_status IS NOT NULL AND stock_delta = 0)
        OR (action = 'RESTATUS' AND from_location_id = to_location_id AND from_status <> to_status
            AND from_location_id IS NOT NULL AND from_status IS NOT NULL AND stock_delta = 0)
        OR (action = 'ADJUST' AND stock_delta <> 0 AND reference_type IS NOT NULL AND reference_id IS NOT NULL)
        OR (action = 'CONSUME' AND stock_delta < 0 AND reference_type = 'reservation' AND reference_id IS NOT NULL)
        OR (action = 'SPLIT_OUT' AND stock_delta < 0 AND peer_balance_id IS NOT NULL AND reference_id IS NOT NULL)
        OR (action = 'SPLIT_IN' AND stock_delta > 0 AND peer_balance_id IS NOT NULL AND reference_id IS NOT NULL)
    );

CREATE TABLE inventory.inventory_policy (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    revision bigint NOT NULL CHECK (revision > 0),
    adjustment_threshold numeric(24,6) NOT NULL CHECK (adjustment_threshold >= 0),
    restrict_expired boolean NOT NULL,
    near_expiry_days integer NOT NULL CHECK (near_expiry_days BETWEEN 0 AND 3650),
    age_young_days integer NOT NULL CHECK (age_young_days BETWEEN 1 AND 36500),
    age_old_days integer NOT NULL CHECK (age_old_days > age_young_days AND age_old_days <= 36501),
    reconciliation_window_minutes integer NOT NULL CHECK (reconciliation_window_minutes BETWEEN 0 AND 10080),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, revision),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id)
);

CREATE VIEW inventory.position AS
SELECT b.*, d.item_id, d.lpn_id, d.lot_id, d.created_at AS received_at, i.code AS item_code, i.base_uom,
       lpn.code AS lpn_code, lot.code AS lot_code, lot.expiration_date, loc.code AS location_code,
       profile.kind AS location_kind,
       CASE WHEN (s.allocatable AND profile.kind = 'STORAGE' AND profile.status = 'ACTIVE'
            AND i.status = 'ACTIVE' AND assignment.status = 'ACTIVE'
            AND (NOT COALESCE(policy.restrict_expired, true) OR lot.expiration_date IS NULL
                 OR lot.expiration_date > (now() AT TIME ZONE 'UTC')::date)
            AND hold.id IS NULL) IS TRUE THEN b.quantity ELSE 0 END AS allocatable_quantity,
       CAST(0 AS numeric) AS reserved_quantity,
       CASE WHEN hold.id IS NOT NULL OR b.status IN ('QUARANTINE','BLOCKED') THEN b.quantity ELSE 0 END AS held_quantity,
       hold.id AS hold_id, hold.reason AS hold_reason
  FROM inventory.inventory_balance b JOIN inventory.lpn_detail d ON d.id = b.detail_id
  JOIN inventory.inventory_lpn lpn ON lpn.id = d.lpn_id
  JOIN master.item_master i ON i.id = d.item_id
  JOIN facility.location_master loc ON loc.id = b.location_id
  JOIN inventory.inventory_status_definition s ON s.code = b.status
  LEFT JOIN inventory.inventory_lot lot ON lot.id = d.lot_id
  LEFT JOIN config.location_profile profile ON profile.location_id = b.location_id
  LEFT JOIN master.item_warehouse assignment ON assignment.item_id = d.item_id
   AND assignment.tenant_id = b.tenant_id AND assignment.warehouse_id = b.warehouse_id
  LEFT JOIN inventory.inventory_hold hold ON hold.balance_id = b.id AND hold.released_at IS NULL
  LEFT JOIN LATERAL (SELECT restrict_expired FROM inventory.inventory_policy p
      WHERE p.tenant_id = b.tenant_id AND p.warehouse_id = b.warehouse_id ORDER BY revision DESC LIMIT 1) policy ON true;

INSERT INTO iam.permission_master (code, name, global_only) VALUES
    ('inventory.reserve', 'Manage inventory reservations', false),
    ('inventory.adjust', 'Request and execute inventory adjustments', false),
    ('inventory.approve', 'Approve sensitive inventory variances and adjustments', false),
    ('inventory.move', 'Manage and confirm inventory movements', false),
    ('inventory.hold', 'Place inventory holds', false),
    ('inventory.release', 'Release inventory holds', false),
    ('inventory.count', 'Plan and submit inventory counts', false),
    ('inventory.reconcile', 'Import inventory snapshots and reconcile', false),
    ('inventory.policy', 'Configure inventory policies', false);

INSERT INTO iam.role_permission (role_id, permission_id)
SELECT r.id, p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN','WAREHOUSE_MANAGER')
  AND p.code IN ('inventory.reserve','inventory.adjust','inventory.approve','inventory.move','inventory.hold',
       'inventory.release','inventory.count','inventory.reconcile','inventory.policy');

GRANT SELECT ON inventory.inventory_status_definition, inventory.position TO warehouse_runtime;
GRANT SELECT, INSERT ON inventory.inventory_policy TO warehouse_runtime;
GRANT USAGE ON SEQUENCE inventory.inventory_policy_id_seq TO warehouse_runtime;
GRANT UPDATE (quantity) ON inventory.inventory_balance TO warehouse_runtime;
GRANT UPDATE (status, detail_id) ON inventory.inventory_serial TO warehouse_runtime;
