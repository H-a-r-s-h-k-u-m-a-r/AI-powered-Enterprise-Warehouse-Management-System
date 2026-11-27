CREATE SCHEMA picking;
INSERT INTO inventory.inventory_status_definition VALUES ('OUTBOUND','Committed outbound stock',false);
ALTER TABLE inventory.inventory_balance DROP CONSTRAINT inventory_balance_status_check;
ALTER TABLE inventory.inventory_transaction DROP CONSTRAINT inventory_transaction_from_status_check;
ALTER TABLE inventory.inventory_transaction DROP CONSTRAINT inventory_transaction_to_status_check;

CREATE TABLE task.execution_location (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    location_id bigint NOT NULL,
    kind varchar(12) NOT NULL CHECK (kind IN ('PICK_BUFFER','PACK_STATION','STAGING')),
    capacity numeric(24,6) NOT NULL CHECK (capacity>0),
    hazmat_allowed boolean NOT NULL,
    route_code varchar(60),
    destination_code varchar(60),
    active boolean NOT NULL DEFAULT true,
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (kind='STAGING' OR (route_code IS NULL AND destination_code IS NULL)),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,location_id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id),
    FOREIGN KEY (warehouse_id,location_id) REFERENCES facility.location_master(warehouse_id,id)
);

CREATE TABLE picking.container (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    order_id bigint NOT NULL,
    lpn_id bigint NOT NULL,
    location_id bigint NOT NULL,
    status varchar(8) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,lpn_id),
    FOREIGN KEY (tenant_id,warehouse_id,order_id) REFERENCES outbound.outbound_order(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,lpn_id) REFERENCES inventory.inventory_lpn(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,location_id) REFERENCES task.execution_location(tenant_id,warehouse_id,location_id)
);

CREATE TABLE picking.confirmation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    allocation_id bigint NOT NULL,
    task_id bigint NOT NULL,
    container_id bigint NOT NULL,
    source_balance_id bigint NOT NULL,
    destination_balance_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    base_uom varchar(16) NOT NULL,
    scanned_item varchar(80) NOT NULL,
    pack_factor numeric(18,6) CHECK (pack_factor>0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (source_balance_id<>destination_balance_id),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,destination_balance_id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,allocation_id) REFERENCES wave.allocation_result(tenant_id,warehouse_id,wave_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,task_id) REFERENCES task.work_task(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,container_id) REFERENCES picking.container(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,source_balance_id) REFERENCES inventory.inventory_balance(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,destination_balance_id) REFERENCES inventory.inventory_balance(tenant_id,warehouse_id,id)
);
CREATE INDEX picking_confirmed_task_idx ON picking.confirmation(tenant_id,warehouse_id,task_id,id);
CREATE INDEX picking_confirmed_allocation_idx ON picking.confirmation(tenant_id,warehouse_id,allocation_id,id);

CREATE FUNCTION picking.apply_confirmation(p_tenant bigint,p_warehouse bigint,p_evidence bigint)
RETURNS bigint
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $apply$
DECLARE
    evidence record;
    updated bigint;
BEGIN
    SELECT c.*,a.line_id,a.order_id INTO evidence
      FROM picking.confirmation c JOIN wave.allocation_result a ON a.id=c.allocation_id AND a.active
      JOIN wave.wave_header w ON w.id=c.wave_id AND w.status='RELEASED'
      JOIN wave.pick_detail p ON p.allocation_id=a.id AND p.task_id=c.task_id
      JOIN task.work_task work ON work.id=p.task_id AND work.status='IN_PROGRESS' AND work.assigned_actor_id=c.actor_id
      JOIN inventory.reservation r ON r.id=a.reservation_id AND r.balance_id=c.source_balance_id
      JOIN picking.container tote ON tote.id=c.container_id AND tote.order_id=a.order_id AND tote.status='OPEN'
      JOIN inventory.inventory_balance target ON target.id=c.destination_balance_id AND target.status='OUTBOUND'
      JOIN inventory.lpn_detail detail ON detail.id=target.detail_id AND detail.lpn_id=tote.lpn_id AND detail.item_id=p.item_id
     WHERE c.tenant_id=p_tenant AND c.warehouse_id=p_warehouse AND c.id=p_evidence
       AND target.quantity=c.quantity AND target.location_id=tote.location_id
       AND r.consumed_quantity=(SELECT sum(x.quantity) FROM picking.confirmation x WHERE x.allocation_id=a.id)
       AND EXISTS (SELECT 1 FROM inventory.inventory_transaction tx WHERE tx.balance_id=target.id
                    AND tx.peer_balance_id=c.source_balance_id AND tx.action='SPLIT_IN' AND tx.stock_delta=c.quantity
                    AND tx.reference_type='picking' AND tx.reference_id=c.task_id AND tx.correlation_id=c.correlation_id)
       AND EXISTS (SELECT 1 FROM inventory.inventory_transaction tx WHERE tx.balance_id=c.source_balance_id
                    AND tx.peer_balance_id=c.destination_balance_id AND tx.action='SPLIT_OUT' AND tx.stock_delta=-c.quantity
                    AND tx.reference_type='picking' AND tx.reference_id=c.task_id AND tx.correlation_id=c.correlation_id);
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Inventory and task evidence is required for confirmation' USING ERRCODE='23514';
    END IF;

    UPDATE outbound.order_fulfillment f SET picked_quantity=f.picked_quantity+evidence.quantity,
           version=f.version+1,updated_at=clock_timestamp()
     WHERE f.tenant_id=p_tenant AND f.warehouse_id=p_warehouse AND f.line_id=evidence.line_id
       AND f.order_id=evidence.order_id AND f.picked_quantity+evidence.quantity<=f.allocated_quantity
       AND f.picked_quantity=(SELECT sum(x.quantity)-evidence.quantity
                          FROM picking.confirmation x JOIN wave.allocation_result a ON a.id=x.allocation_id
                         WHERE a.tenant_id=p_tenant AND a.warehouse_id=p_warehouse AND a.line_id=evidence.line_id)
    RETURNING f.id INTO updated;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Pick quantity is inconsistent with outbound commitments' USING ERRCODE='23514';
    END IF;
    RETURN updated;
END
$apply$;
REVOKE ALL ON FUNCTION picking.apply_confirmation(bigint,bigint,bigint) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION picking.apply_confirmation(bigint,bigint,bigint) TO warehouse_runtime;

GRANT SELECT,INSERT ON task.execution_location TO warehouse_runtime;
GRANT UPDATE (capacity,hazmat_allowed,route_code,destination_code,active,version) ON task.execution_location TO warehouse_runtime;
GRANT USAGE ON SEQUENCE task.execution_location_id_seq TO warehouse_runtime;
GRANT USAGE ON SCHEMA picking TO warehouse_runtime;
GRANT SELECT,INSERT ON ALL TABLES IN SCHEMA picking TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA picking TO warehouse_runtime;
GRANT UPDATE (status,version) ON picking.container TO warehouse_runtime;
