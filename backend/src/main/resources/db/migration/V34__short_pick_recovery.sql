CREATE TABLE picking.short_pick (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    allocation_id bigint NOT NULL,
    task_id bigint NOT NULL,
    source_balance_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    reason varchar(24) NOT NULL CHECK (reason IN ('MISSING_STOCK','DAMAGED','WRONG_LOCATION','INVALID_LPN',
       'INSUFFICIENT','BARCODE_MISMATCH','LOT_SERIAL_MISMATCH')),
    description varchar(500) NOT NULL CHECK (btrim(description)<>''),
    status varchar(8) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','RESOLVED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,allocation_id) REFERENCES wave.allocation_result(tenant_id,warehouse_id,wave_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,task_id) REFERENCES task.work_task(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,source_balance_id) REFERENCES inventory.inventory_balance(tenant_id,warehouse_id,id)
);
CREATE UNIQUE INDEX open_short_pick_idx ON picking.short_pick(tenant_id,warehouse_id,task_id) WHERE status='OPEN';

CREATE TABLE picking.short_pick_resolution (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    short_pick_id bigint NOT NULL,
    action varchar(12) NOT NULL CHECK (action IN ('RETRY','RECOUNT','REALLOCATE','REPLENISH','BACKORDER')),
    notes varchar(500) NOT NULL CHECK (btrim(notes)<>''),
    backorder_id bigint,
    count_plan_id bigint,
    replenishment_id bigint,
    replacement_balance_id bigint,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((action='BACKORDER')=(backorder_id IS NOT NULL)),
    CHECK ((action='RECOUNT')=(count_plan_id IS NOT NULL)),
    CHECK ((action='REPLENISH')=(replenishment_id IS NOT NULL)),
    CHECK ((action='REALLOCATE')=(replacement_balance_id IS NOT NULL)),
    FOREIGN KEY (tenant_id,warehouse_id,short_pick_id) REFERENCES picking.short_pick(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,backorder_id) REFERENCES outbound.order_backorder(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,count_plan_id) REFERENCES inventory.count_plan(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,replenishment_id) REFERENCES replenishment.request(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,replacement_balance_id) REFERENCES inventory.inventory_balance(tenant_id,warehouse_id,id)
);
CREATE UNIQUE INDEX single_short_backorder_idx ON picking.short_pick_resolution(tenant_id,warehouse_id,short_pick_id) WHERE action='BACKORDER';

CREATE VIEW picking.effective_allocation AS
SELECT a.*,a.quantity-COALESCE(disposed.quantity,0) AS committed_quantity
FROM wave.allocation_result a
LEFT JOIN LATERAL (SELECT sum(x.quantity) AS quantity FROM picking.short_pick x
                   JOIN picking.short_pick_resolution resolution ON resolution.short_pick_id=x.id AND resolution.action='BACKORDER'
                   WHERE x.allocation_id=a.id AND x.status='RESOLVED') disposed ON true;

CREATE FUNCTION picking.apply_backorder(p_tenant bigint,p_warehouse bigint,p_resolution bigint)
RETURNS bigint
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $apply$
DECLARE evidence record;
DECLARE updated bigint;
BEGIN
    SELECT s.quantity,a.line_id,a.order_id INTO evidence
      FROM picking.short_pick_resolution resolution JOIN picking.short_pick s ON s.id=resolution.short_pick_id AND s.status='OPEN'
      JOIN wave.allocation_result a ON a.id=s.allocation_id AND a.active
      JOIN task.work_task t ON t.id=s.task_id AND t.status='EXCEPTION'
      JOIN wave.pick_detail pick ON pick.task_id=t.id AND pick.allocation_id=a.id
      JOIN inventory.reservation r ON r.id=a.reservation_id AND r.status='RELEASED'
      JOIN outbound.order_backorder b ON b.id=resolution.backorder_id AND b.status='OPEN'
     WHERE resolution.tenant_id=p_tenant AND resolution.warehouse_id=p_warehouse AND resolution.id=p_resolution
       AND resolution.action='BACKORDER' AND b.order_id=a.order_id AND b.line_id=a.line_id AND b.quantity=s.quantity
       AND r.reserved_quantity-r.consumed_quantity=s.quantity;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Short-pick disposition requires released reservation and backorder evidence' USING ERRCODE='23514';
    END IF;
    UPDATE outbound.order_fulfillment f SET allocated_quantity=f.allocated_quantity-evidence.quantity,
          version=f.version+1,updated_at=clock_timestamp()
     WHERE f.tenant_id=p_tenant AND f.warehouse_id=p_warehouse AND f.line_id=evidence.line_id AND f.order_id=evidence.order_id
       AND f.allocated_quantity-evidence.quantity>=f.picked_quantity
       AND f.allocated_quantity=(SELECT sum(a.committed_quantity) FROM picking.effective_allocation a
                                 WHERE a.tenant_id=p_tenant AND a.warehouse_id=p_warehouse AND a.line_id=evidence.line_id AND a.active)
    RETURNING f.id INTO updated;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Backorder quantity is inconsistent with active outbound commitments' USING ERRCODE='23514';
    END IF;
    RETURN updated;
END
$apply$;
REVOKE ALL ON FUNCTION picking.apply_backorder(bigint,bigint,bigint) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION picking.apply_backorder(bigint,bigint,bigint) TO warehouse_runtime;

GRANT SELECT,INSERT ON picking.short_pick,picking.short_pick_resolution TO warehouse_runtime;
GRANT SELECT ON picking.effective_allocation TO warehouse_runtime;
GRANT USAGE ON SEQUENCE picking.short_pick_id_seq,picking.short_pick_resolution_id_seq TO warehouse_runtime;
GRANT UPDATE (status,version) ON picking.short_pick TO warehouse_runtime;
