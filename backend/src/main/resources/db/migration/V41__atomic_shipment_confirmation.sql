ALTER TABLE outbound.outbound_order DROP CONSTRAINT outbound_order_status_check;
ALTER TABLE outbound.outbound_order ADD CHECK (status IN ('DRAFT','OPEN','CANCELLED','SPLIT','SHIPPED'));
ALTER TABLE outbound.outbound_order_line DROP CONSTRAINT outbound_order_line_status_check;
ALTER TABLE outbound.outbound_order_line ADD CHECK (status IN ('DRAFT','OPEN','BACKORDERED','CANCELLED','SPLIT','SHIPPED'));
ALTER TABLE outbound.order_release_request DROP CONSTRAINT order_release_request_status_check;
ALTER TABLE outbound.order_release_request ADD CHECK (status IN ('REQUESTED','CANCELLED','RELEASED','COMPLETED'));
ALTER TABLE wave.wave_header DROP CONSTRAINT wave_header_status_check;
ALTER TABLE wave.wave_header ADD CHECK (status IN ('DRAFT','PLANNING','PLANNED','PLAN_FAILED','HELD','RELEASING','RELEASED',
   'RELEASE_FAILED','CANCELLING','CANCELLED','COMPLETED'));
ALTER TABLE wave.wave_release DROP CONSTRAINT wave_release_status_check;
ALTER TABLE wave.wave_release ADD CHECK (status IN ('RELEASED','CANCELLED','COMPLETED'));

ALTER TABLE inventory.inventory_transaction DROP CONSTRAINT inventory_ledger_action;
ALTER TABLE inventory.inventory_transaction ADD CONSTRAINT inventory_ledger_action CHECK (
    (action='RECEIVE' AND from_location_id IS NULL AND from_status IS NULL AND stock_delta>0 AND prior_quantity=0)
    OR (action='MOVE' AND from_location_id<>to_location_id AND from_status=to_status
        AND from_location_id IS NOT NULL AND from_status IS NOT NULL AND stock_delta=0)
    OR (action='RESTATUS' AND from_location_id=to_location_id AND from_status<>to_status
        AND from_location_id IS NOT NULL AND from_status IS NOT NULL AND stock_delta=0)
    OR (action='ADJUST' AND stock_delta<>0 AND reference_type IS NOT NULL AND reference_id IS NOT NULL)
    OR (action='CONSUME' AND stock_delta<0 AND reference_type='reservation' AND reference_id IS NOT NULL)
    OR (action='SPLIT_OUT' AND stock_delta<0 AND peer_balance_id IS NOT NULL AND reference_id IS NOT NULL)
    OR (action='SPLIT_IN' AND stock_delta>0 AND peer_balance_id IS NOT NULL AND reference_id IS NOT NULL)
    OR (action='SHIP' AND stock_delta<0 AND after_quantity=0 AND reference_type='shipment_confirmation'
        AND reference_id IS NOT NULL AND from_location_id=to_location_id AND from_status='OUTBOUND' AND to_status='OUTBOUND')
);
ALTER TABLE inventory.inventory_transaction ADD UNIQUE (tenant_id,warehouse_id,id);
CREATE UNIQUE INDEX single_physical_shipment_per_balance_idx ON inventory.inventory_transaction(tenant_id,warehouse_id,balance_id)
    WHERE action='SHIP';

CREATE TABLE shipping.confirmation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    shipment_id bigint NOT NULL, load_id bigint NOT NULL, closure_id bigint NOT NULL,
    request_key varchar(120) NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,shipment_id),
    UNIQUE (tenant_id,warehouse_id,request_key),
    FOREIGN KEY (tenant_id,warehouse_id,shipment_id) REFERENCES shipping.shipment(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,load_id) REFERENCES loading.load_header(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,closure_id) REFERENCES loading.closure(tenant_id,warehouse_id,id)
);
CREATE TABLE shipping.confirmation_line (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    confirmation_id bigint NOT NULL, shipment_line_id bigint NOT NULL, ledger_transaction_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,shipment_line_id), UNIQUE (tenant_id,warehouse_id,ledger_transaction_id),
    FOREIGN KEY (tenant_id,warehouse_id,confirmation_id) REFERENCES shipping.confirmation(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,shipment_line_id) REFERENCES shipping.shipment_line(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,ledger_transaction_id) REFERENCES inventory.inventory_transaction(tenant_id,warehouse_id,id)
);
CREATE INDEX shipping_proof_by_confirmation_idx ON shipping.confirmation_line(tenant_id,warehouse_id,confirmation_id);

CREATE TABLE shipping.confirmation_failure (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, shipment_id bigint NOT NULL,
    request_key varchar(120) NOT NULL, shipment_version bigint NOT NULL, reason varchar(500) NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,shipment_id,request_key),
    FOREIGN KEY (tenant_id,warehouse_id,shipment_id) REFERENCES shipping.shipment(tenant_id,warehouse_id,id)
);
GRANT SELECT,INSERT ON shipping.confirmation,shipping.confirmation_line,shipping.confirmation_failure TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA shipping TO warehouse_runtime;

CREATE FUNCTION shipping.apply_confirmation(p_tenant bigint,p_warehouse bigint,p_proof bigint)
RETURNS integer LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $apply$
DECLARE
    plan record;
    expected integer;
    changed integer;
BEGIN
    SELECT proof.*,d.dock_location_id INTO plan
      FROM shipping.confirmation proof JOIN shipping.shipment s ON s.id=proof.shipment_id AND s.status='PLANNED'
      JOIN loading.load_header h ON h.id=proof.load_id AND h.status='CLOSED'
      JOIN inbound.dock_appointment d ON d.id=h.appointment_id AND d.status='ARRIVED' AND d.direction='OUTBOUND'
      JOIN loading.current_closure c ON c.id=proof.closure_id AND c.load_id=h.id AND c.load_version=h.version
      JOIN loading.load_shipment k ON k.load_id=h.id AND k.shipment_id=s.id AND k.active
     WHERE proof.tenant_id=p_tenant AND proof.warehouse_id=p_warehouse AND proof.id=p_proof;
    IF NOT FOUND THEN RAISE EXCEPTION 'A current closed load is required for shipment' USING ERRCODE='23514'; END IF;

    IF EXISTS (
         SELECT 1 FROM shipping.confirmation_line proof
          JOIN shipping.shipment_line sl ON sl.id=proof.shipment_line_id
          JOIN shipping.shipment_carton member ON member.id=sl.membership_id
          JOIN packing.effective_content content ON content.id=sl.content_id
          JOIN packing.carton b ON b.id=member.carton_id
          JOIN inventory.inventory_balance stock ON stock.id=sl.balance_id
          JOIN inventory.inventory_transaction tx ON tx.id=proof.ledger_transaction_id
          JOIN wave.allocation_result a ON a.id=sl.allocation_id
          JOIN inventory.reservation r ON r.id=a.reservation_id
         WHERE proof.confirmation_id=p_proof AND (
               sl.shipment_id<>plan.shipment_id OR NOT member.active OR b.status<>'LOADED' OR b.location_id<>plan.dock_location_id
               OR stock.quantity<>0 OR stock.status<>'OUTBOUND' OR stock.location_id<>plan.dock_location_id
               OR content.carton_id<>b.id OR content.balance_id<>stock.id OR content.quantity<>sl.quantity OR proof.quantity<>sl.quantity
               OR tx.action<>'SHIP' OR tx.reference_type<>'shipment_confirmation' OR tx.reference_id<>p_proof
               OR tx.balance_id<>stock.id OR tx.stock_delta<>-sl.quantity OR tx.correlation_id<>plan.correlation_id
               OR NOT a.active OR a.line_id<>sl.line_id OR a.order_id<>sl.order_id OR a.wave_id<>sl.wave_id
               OR r.consumed_quantity<sl.quantity OR NOT EXISTS (
                 SELECT 1 FROM loading.assignment x JOIN loading.scan scan ON scan.assignment_id=x.id AND scan.action='LOAD' AND scan.accepted
                 WHERE x.load_id=plan.load_id AND x.membership_id=member.id AND x.status='LOADED' AND x.carton_id=b.id
               ) OR NOT EXISTS (
                 SELECT 1 FROM wave.order_commitment k
                 WHERE k.tenant_id=p_tenant AND k.warehouse_id=p_warehouse AND k.wave_id=a.wave_id AND k.order_id=a.order_id AND k.active
               ))
    ) OR EXISTS (
         SELECT 1 FROM shipping.shipment_line sl JOIN shipping.shipment_carton m ON m.id=sl.membership_id AND m.active
          LEFT JOIN shipping.confirmation_line c ON c.shipment_line_id=sl.id AND c.confirmation_id=p_proof
          LEFT JOIN packing.effective_content content ON content.id=sl.content_id
         WHERE sl.tenant_id=p_tenant AND sl.warehouse_id=p_warehouse AND sl.shipment_id=plan.shipment_id
           AND (c.id IS NULL OR content.id IS NULL)
    ) THEN RAISE EXCEPTION 'Exact carton membership and signed inventory deductions are required' USING ERRCODE='23514'; END IF;

    SELECT count(DISTINCT s.line_id) INTO expected FROM shipping.confirmation_line c JOIN shipping.shipment_line s ON s.id=c.shipment_line_id
     WHERE c.confirmation_id=p_proof;
    IF expected=0 THEN RAISE EXCEPTION 'The shipment confirmation is empty' USING ERRCODE='23514'; END IF;

    WITH delta AS (
         SELECT s.line_id,s.order_id,sum(c.quantity) AS quantity FROM shipping.confirmation_line c
           JOIN shipping.shipment_line s ON s.id=c.shipment_line_id WHERE c.confirmation_id=p_proof GROUP BY s.line_id,s.order_id
    )
    UPDATE outbound.order_fulfillment f SET shipped_quantity=f.shipped_quantity+d.quantity,version=f.version+1,updated_at=clock_timestamp()
       FROM delta d
      WHERE f.tenant_id=p_tenant AND f.warehouse_id=p_warehouse AND f.line_id=d.line_id AND f.order_id=d.order_id
        AND f.shipped_quantity+d.quantity<=f.packed_quantity
        AND f.shipped_quantity=(SELECT COALESCE(sum(c.quantity),0) FROM shipping.confirmation_line c
            JOIN shipping.shipment_line s ON s.id=c.shipment_line_id JOIN shipping.confirmation old_proof ON old_proof.id=c.confirmation_id
            JOIN shipping.shipment old_shipment ON old_shipment.id=old_proof.shipment_id AND old_shipment.status='CONFIRMED'
           WHERE c.tenant_id=p_tenant AND c.warehouse_id=p_warehouse AND s.line_id=f.line_id AND c.confirmation_id<>p_proof);
    GET DIAGNOSTICS changed = ROW_COUNT;
    IF changed<>expected THEN RAISE EXCEPTION 'The shipped counter would disagree with confirmed packing and deduction records' USING ERRCODE='23514'; END IF;
    RETURN changed;
END
$apply$;
REVOKE ALL ON FUNCTION shipping.apply_confirmation(bigint,bigint,bigint) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION shipping.apply_confirmation(bigint,bigint,bigint) TO warehouse_runtime;

-- A fresh commitment can add demand above shipped history after the previous release ends.
CREATE OR REPLACE FUNCTION wave.apply_outbound_allocation(p_tenant bigint,p_warehouse bigint,p_wave bigint,p_release bigint,p_reverse boolean)
RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog
AS $apply$
DECLARE
    line_count integer;
    updated integer;
BEGIN
    IF p_reverse IS NULL THEN
        RAISE EXCEPTION 'Specify the requested wave transition' USING ERRCODE='23514';
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM wave.wave_header w JOIN wave.wave_release r ON r.tenant_id=w.tenant_id
           AND r.warehouse_id=w.warehouse_id AND r.wave_id=w.id AND r.plan_id=w.active_plan_id
        WHERE w.tenant_id=p_tenant AND w.warehouse_id=p_warehouse AND w.id=p_wave AND r.id=p_release
          AND w.status=CASE WHEN p_reverse THEN 'CANCELLING' ELSE 'RELEASING' END AND r.status='RELEASED'
    ) THEN
        RAISE EXCEPTION 'Wave release transition is required' USING ERRCODE='23514';
    END IF;

    IF EXISTS (
        SELECT 1 FROM wave.allocation_result a
         JOIN wave.wave_release wr ON wr.id=a.release_id
         JOIN wave.allocation_candidate c ON c.id=a.candidate_id
         JOIN wave.allocation_request r ON r.id=c.request_id
         JOIN wave.plan_detail d ON d.id=r.detail_id
         JOIN wave.order_commitment k ON k.wave_id=a.wave_id AND k.release_id=a.release_id AND k.order_id=a.order_id
         JOIN outbound.order_release_request o ON o.id=k.release_request_id
         JOIN inventory.reservation b ON b.id=a.reservation_id
         JOIN inventory.demand_reference m ON m.id=b.demand_id
         LEFT JOIN wave.pick_detail p ON p.allocation_id=a.id
         LEFT JOIN task.work_task t ON t.id=p.task_id
        WHERE a.tenant_id=p_tenant AND a.warehouse_id=p_warehouse AND a.wave_id=p_wave AND a.release_id=p_release AND a.active
          AND (NOT k.active OR o.status<>'RELEASED' OR a.plan_id<>wr.plan_id OR d.order_id<>a.order_id OR d.line_id<>a.line_id
              OR a.quantity<>c.selected_quantity OR b.balance_id<>c.balance_id OR b.item_id<>d.item_id
              OR b.reserved_quantity<>a.quantity OR b.remaining_quantity<>a.quantity OR b.consumed_quantity<>0
              OR b.status<>'ACTIVE' OR (NOT p_reverse AND b.expires_at<=statement_timestamp()) OR m.source<>'WAVE'
              OR m.business_reference<>'WAVE:'||p_wave||':LINE:'||a.line_id
              OR p.id IS NULL OR p.quantity<>a.quantity OR t.task_type<>'PICK' OR t.status<>'READY' OR t.assigned_actor_id IS NOT NULL
              OR t.version<>0)
    ) THEN
        RAISE EXCEPTION 'Allocation, reservation or task evidence is inconsistent' USING ERRCODE='23514';
    END IF;

    IF EXISTS (
        SELECT 1 FROM wave.plan_detail d JOIN wave.wave_release r ON r.plan_id=d.plan_id AND r.id=p_release
          LEFT JOIN LATERAL (SELECT sum(quantity) AS amount FROM wave.allocation_result a
            WHERE a.tenant_id=p_tenant AND a.warehouse_id=p_warehouse AND a.release_id=p_release
              AND a.line_id=d.line_id AND a.active) totals ON true
        WHERE d.tenant_id=p_tenant AND d.warehouse_id=p_warehouse AND d.wave_id=p_wave
           AND d.planned_quantity<>COALESCE(totals.amount,0)
    ) THEN
        RAISE EXCEPTION 'Committed quantities must match the released plan' USING ERRCODE='23514';
    END IF;

    SELECT count(DISTINCT line_id) INTO line_count FROM wave.allocation_result
    WHERE tenant_id=p_tenant AND warehouse_id=p_warehouse AND wave_id=p_wave AND release_id=p_release AND active;
    IF line_count=0 THEN
        RAISE EXCEPTION 'No committed allocation lines' USING ERRCODE='23514';
    END IF;

    WITH totals AS (
        SELECT line_id,order_id,sum(quantity) AS amount
          FROM wave.allocation_result
         WHERE tenant_id=p_tenant AND warehouse_id=p_warehouse AND wave_id=p_wave AND release_id=p_release AND active
         GROUP BY line_id,order_id
    )
    UPDATE outbound.order_fulfillment f SET allocated_quantity=f.shipped_quantity+CASE WHEN p_reverse THEN 0 ELSE totals.amount END,
       version=f.version+1,updated_at=clock_timestamp()
    FROM totals WHERE f.tenant_id=p_tenant AND f.warehouse_id=p_warehouse AND f.line_id=totals.line_id AND f.order_id=totals.order_id
        AND f.planned_quantity=0 AND f.picked_quantity=f.shipped_quantity AND f.packed_quantity=f.shipped_quantity
        AND f.allocated_quantity=f.shipped_quantity+CASE WHEN p_reverse THEN totals.amount ELSE 0 END;
    GET DIAGNOSTICS updated = ROW_COUNT;
    IF updated<>line_count THEN
        RAISE EXCEPTION 'Outbound fulfillment advanced before the transition' USING ERRCODE='23514';
    END IF;
    UPDATE outbound.outbound_order o SET version=o.version+1,updated_at=clock_timestamp()
    WHERE o.tenant_id=p_tenant AND o.warehouse_id=p_warehouse AND EXISTS (
        SELECT 1 FROM wave.order_commitment k WHERE k.tenant_id=o.tenant_id AND k.warehouse_id=o.warehouse_id
            AND k.order_id=o.id AND k.wave_id=p_wave AND k.release_id=p_release AND k.active
    );
    RETURN updated;
END
$apply$;
