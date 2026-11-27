ALTER TABLE inventory.demand_reference DROP CONSTRAINT demand_reference_source_check;
ALTER TABLE inventory.demand_reference ADD CHECK (source IN ('INTERNAL','EXTERNAL','FULFILLMENT','WAVE'));

ALTER TABLE outbound.order_release_request ADD UNIQUE (tenant_id,warehouse_id,order_id,id);
ALTER TABLE wave.order_commitment DROP CONSTRAINT order_commitment_release_request_id_fkey;
ALTER TABLE wave.order_commitment ADD FOREIGN KEY (tenant_id,warehouse_id,order_id,release_request_id)
    REFERENCES outbound.order_release_request(tenant_id,warehouse_id,order_id,id);
ALTER TABLE wave.allocation_result ADD FOREIGN KEY (tenant_id,warehouse_id,wave_id,release_id,order_id)
    REFERENCES wave.order_commitment(tenant_id,warehouse_id,wave_id,release_id,order_id);
GRANT INSERT (tenant_id,warehouse_id,order_id,planning_reference,status,actor_id,correlation_id)
    ON outbound.order_release_request TO warehouse_runtime;
GRANT UPDATE (status,version) ON outbound.order_release_request TO warehouse_runtime;
GRANT UPDATE (template_id,strategy_id,policy_id) ON wave.wave_header TO warehouse_runtime;

CREATE TABLE wave.release_backorder (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    release_id bigint NOT NULL,
    backorder_id bigint NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,backorder_id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id,release_id) REFERENCES wave.wave_release(tenant_id,warehouse_id,wave_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,backorder_id) REFERENCES outbound.order_backorder(tenant_id,warehouse_id,id)
);
GRANT SELECT, INSERT ON wave.release_backorder TO warehouse_runtime;
GRANT USAGE ON SEQUENCE wave.release_backorder_id_seq TO warehouse_runtime;

CREATE FUNCTION wave.apply_outbound_allocation(p_tenant bigint,p_warehouse bigint,p_wave bigint,p_release bigint,p_reverse boolean)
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
    UPDATE outbound.order_fulfillment f SET allocated_quantity=CASE WHEN p_reverse THEN 0 ELSE totals.amount END,
       version=f.version+1,updated_at=clock_timestamp()
    FROM totals WHERE f.tenant_id=p_tenant AND f.warehouse_id=p_warehouse AND f.line_id=totals.line_id AND f.order_id=totals.order_id
        AND f.planned_quantity=0 AND f.picked_quantity=0 AND f.packed_quantity=0 AND f.shipped_quantity=0
        AND f.allocated_quantity=CASE WHEN p_reverse THEN totals.amount ELSE 0 END;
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
REVOKE ALL ON FUNCTION wave.apply_outbound_allocation(bigint,bigint,bigint,bigint,boolean) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION wave.apply_outbound_allocation(bigint,bigint,bigint,bigint,boolean) TO warehouse_runtime;
