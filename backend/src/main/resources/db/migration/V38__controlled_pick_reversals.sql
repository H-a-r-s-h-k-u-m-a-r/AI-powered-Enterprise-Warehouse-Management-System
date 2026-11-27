CREATE TABLE picking.reversal (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, confirmation_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    reason varchar(500) NOT NULL CHECK (btrim(reason)<>''),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,confirmation_id),
    FOREIGN KEY (tenant_id,warehouse_id,confirmation_id) REFERENCES picking.confirmation(tenant_id,warehouse_id,id)
);
CREATE VIEW picking.effective_confirmation AS
SELECT p.* FROM picking.confirmation p
WHERE NOT EXISTS (SELECT 1 FROM picking.reversal r WHERE r.confirmation_id=p.id);

ALTER TABLE inventory.reservation_history DROP CONSTRAINT reservation_history_action_check;
ALTER TABLE inventory.reservation_history ADD CHECK (action IN ('RESERVE','CONSUME','CANCEL','RELEASE','EXPIRE','RELOCATE','RETURN'));

CREATE FUNCTION picking.apply_reversal(p_tenant bigint,p_warehouse bigint,p_reversal bigint)
RETURNS bigint LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $apply$
DECLARE evidence record;
DECLARE updated bigint;
DECLARE net_quantity numeric;
BEGIN
    SELECT r.quantity,a.line_id,a.order_id INTO evidence
      FROM picking.reversal r JOIN picking.confirmation p ON p.id=r.confirmation_id AND p.quantity=r.quantity
      JOIN wave.allocation_result a ON a.id=p.allocation_id AND a.active
      JOIN wave.wave_header w ON w.id=a.wave_id AND w.status='RELEASED'
      JOIN inventory.reservation held ON held.id=a.reservation_id AND held.balance_id=p.source_balance_id AND held.status='ACTIVE'
     WHERE r.tenant_id=p_tenant AND r.warehouse_id=p_warehouse AND r.id=p_reversal
       AND NOT EXISTS (SELECT 1 FROM packing.effective_content c WHERE c.pick_confirmation_id=p.id)
       AND held.consumed_quantity=(SELECT COALESCE(sum(c.quantity),0) FROM picking.effective_confirmation c WHERE c.allocation_id=a.id)
       AND EXISTS (SELECT 1 FROM inventory.inventory_transaction movement
          WHERE movement.balance_id=p.source_balance_id AND movement.peer_balance_id=p.destination_balance_id
            AND movement.reference_type='picking_reverse' AND movement.reference_id=p.id AND movement.stock_delta=r.quantity
            AND movement.action='SPLIT_IN' AND movement.correlation_id=r.correlation_id)
       AND EXISTS (SELECT 1 FROM inventory.inventory_transaction movement
          WHERE movement.balance_id=p.destination_balance_id AND movement.peer_balance_id=p.source_balance_id
            AND movement.reference_type='picking_reverse' AND movement.reference_id=p.id AND movement.stock_delta=-r.quantity
            AND movement.action='SPLIT_OUT' AND movement.correlation_id=r.correlation_id);
    IF NOT FOUND THEN RAISE EXCEPTION 'A pick reversal requires the original unpacked stock movement' USING ERRCODE='23514'; END IF;
    SELECT COALESCE(sum(p.quantity),0) INTO net_quantity FROM picking.effective_confirmation p
      JOIN wave.allocation_result a ON a.id=p.allocation_id
     WHERE a.tenant_id=p_tenant AND a.warehouse_id=p_warehouse AND a.line_id=evidence.line_id AND a.order_id=evidence.order_id;
    UPDATE outbound.order_fulfillment f SET picked_quantity=net_quantity,version=f.version+1,updated_at=clock_timestamp()
     WHERE f.tenant_id=p_tenant AND f.warehouse_id=p_warehouse AND f.line_id=evidence.line_id AND f.order_id=evidence.order_id
       AND f.picked_quantity=net_quantity+evidence.quantity AND f.packed_quantity<=net_quantity
    RETURNING f.id INTO updated;
    IF NOT FOUND THEN RAISE EXCEPTION 'Picked quantity has moved downstream' USING ERRCODE='23514'; END IF;
    RETURN updated;
END
$apply$;
REVOKE ALL ON FUNCTION picking.apply_reversal(bigint,bigint,bigint) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION picking.apply_reversal(bigint,bigint,bigint) TO warehouse_runtime;
GRANT SELECT,INSERT ON picking.reversal TO warehouse_runtime;
GRANT SELECT ON picking.effective_confirmation TO warehouse_runtime;
GRANT USAGE ON SEQUENCE picking.reversal_id_seq TO warehouse_runtime;

CREATE OR REPLACE FUNCTION picking.apply_confirmation(p_tenant bigint,p_warehouse bigint,p_evidence bigint)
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
       AND r.consumed_quantity=(SELECT sum(x.quantity) FROM picking.effective_confirmation x WHERE x.allocation_id=a.id)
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
                          FROM picking.effective_confirmation x JOIN wave.allocation_result a ON a.id=x.allocation_id
                         WHERE a.tenant_id=p_tenant AND a.warehouse_id=p_warehouse AND a.line_id=evidence.line_id)
    RETURNING f.id INTO updated;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Pick quantity is inconsistent with outbound commitments' USING ERRCODE='23514';
    END IF;
    RETURN updated;
END
$apply$;

CREATE OR REPLACE VIEW wave.execution_progress AS
WITH allocations AS (
    SELECT wave_id,COALESCE(sum(committed_quantity) FILTER (WHERE active),0) AS allocated_quantity
    FROM picking.effective_allocation GROUP BY wave_id
), picks AS (
    SELECT wave_id,sum(quantity) AS picked_quantity,max(created_at) AS observed_at
    FROM picking.effective_confirmation GROUP BY wave_id
), boxes AS (
    SELECT p.wave_id,sum(c.quantity) AS packed_quantity,
           COALESCE(sum(c.quantity) FILTER (WHERE b.status='STAGED'),0) AS staged_quantity,
           count(DISTINCT b.id) FILTER (WHERE b.status='OPEN') AS open_cartons,max(c.created_at) AS observed_at
    FROM packing.effective_content c JOIN picking.confirmation p ON p.id=c.pick_confirmation_id
    JOIN packing.carton b ON b.id=c.carton_id GROUP BY p.wave_id
), work AS (
    SELECT p.wave_id,count(*) FILTER (WHERE t.status='IN_PROGRESS') AS started_tasks,
           count(*) FILTER (WHERE t.status='BLOCKED') AS blocked_tasks,
           count(*) FILTER (WHERE t.status='EXCEPTION') AS task_exceptions
    FROM wave.pick_detail p JOIN task.work_task t ON t.id=p.task_id GROUP BY p.wave_id
), open_sessions AS (
    SELECT c.wave_id,count(DISTINCT s.id) AS active_sessions
    FROM packing.station_session s JOIN wave.order_commitment c ON c.order_id=s.order_id AND c.active
    WHERE s.status='OPEN' GROUP BY c.wave_id
), facts AS (
    SELECT w.id,w.tenant_id,w.warehouse_id,w.code,w.status AS wave_status,w.version,w.correlation_id,
        COALESCE(allocations.allocated_quantity,0) AS allocated_quantity,COALESCE(picks.picked_quantity,0) AS picked_quantity,
        COALESCE(boxes.packed_quantity,0) AS packed_quantity,COALESCE(boxes.staged_quantity,0) AS staged_quantity,
        COALESCE(work.blocked_tasks,0) AS blocked_tasks,COALESCE(work.started_tasks,0) AS started_tasks,
        COALESCE(work.task_exceptions,0) AS task_exceptions,COALESCE(boxes.open_cartons,0) AS open_cartons,
        COALESCE(open_sessions.active_sessions,0) AS active_sessions,
        greatest(w.updated_at,picks.observed_at,boxes.observed_at) AS observed_at
    FROM wave.wave_header w LEFT JOIN allocations ON allocations.wave_id=w.id LEFT JOIN picks ON picks.wave_id=w.id
    LEFT JOIN boxes ON boxes.wave_id=w.id LEFT JOIN work ON work.wave_id=w.id LEFT JOIN open_sessions ON open_sessions.wave_id=w.id
)
SELECT facts.*,CASE WHEN wave_status<>'RELEASED' THEN wave_status::text
       WHEN task_exceptions>0 THEN 'EXECUTION_EXCEPTION'
       WHEN allocated_quantity>0 AND staged_quantity=allocated_quantity THEN 'READY_FOR_SHIPMENT'
       WHEN allocated_quantity>0 AND packed_quantity=allocated_quantity AND open_cartons=0 THEN 'PACKING_COMPLETED'
       WHEN packed_quantity>0 OR active_sessions>0 THEN 'PACKING_IN_PROGRESS'
       WHEN allocated_quantity>0 AND picked_quantity=allocated_quantity THEN 'PICKING_COMPLETED'
       WHEN picked_quantity>0 THEN 'PARTIALLY_PICKED'
       WHEN started_tasks>0 THEN 'PICKING_IN_PROGRESS' ELSE 'RELEASED' END AS status
FROM facts;

CREATE OR REPLACE VIEW task.execution_finding AS
WITH pick_totals AS (
    SELECT allocation_id,sum(quantity) AS quantity FROM picking.effective_confirmation GROUP BY allocation_id
), pack_totals AS (
    SELECT pick_confirmation_id,sum(quantity) AS quantity FROM packing.effective_content GROUP BY pick_confirmation_id
), fulfillment AS (
    SELECT DISTINCT a.tenant_id,a.warehouse_id,a.wave_id,a.line_id,f.allocated_quantity,f.picked_quantity,f.packed_quantity
    FROM picking.effective_allocation a JOIN outbound.order_fulfillment f ON f.line_id=a.line_id WHERE a.active
), counters AS (
    SELECT wave_id,sum(allocated_quantity) AS allocated_quantity,sum(picked_quantity) AS picked_quantity,sum(packed_quantity) AS packed_quantity
    FROM fulfillment GROUP BY wave_id
), confirmed_events AS (
    SELECT p.tenant_id,p.warehouse_id,p.wave_id,p.id,p.correlation_id,p.created_at,'pick_confirmation'::text AS entity,
           'pick.confirmed'::text AS expected,14 AS namespace FROM picking.confirmation p
    UNION ALL
    SELECT p.tenant_id,p.warehouse_id,p.wave_id,c.id,c.correlation_id,c.created_at,'carton_content','carton.packed',15
      FROM packing.carton_content c JOIN picking.confirmation p ON p.id=c.pick_confirmation_id
    UNION ALL
    SELECT s.tenant_id,s.warehouse_id,k.wave_id,s.carton_id,c.correlation_id,c.created_at,'carton','carton.staged',16
      FROM packing.staging_confirmation c JOIN packing.staging_assignment s ON s.id=c.assignment_id
      JOIN packing.carton b ON b.id=s.carton_id JOIN wave.order_commitment k ON k.order_id=b.order_id AND k.active
    UNION ALL
    SELECT c.tenant_id,c.warehouse_id,r.wave_id,r.id,c.correlation_id,c.created_at,'replenishment','replenishment.completed',17
      FROM replenishment.confirmation c JOIN replenishment.request r ON r.id=c.request_id
    UNION ALL
    SELECT g.tenant_id,g.warehouse_id,COALESCE(p.wave_id,k.wave_id),g.id,g.correlation_id,g.created_at,'label_generation','label.generated',18
      FROM packing.label_generation g JOIN packing.label_request r ON r.id=g.request_id
      LEFT JOIN wave.pick_detail p ON p.task_id=r.task_id LEFT JOIN packing.carton b ON b.id=r.carton_id
      LEFT JOIN wave.order_commitment k ON k.order_id=b.order_id AND k.active
), facts AS (
    SELECT (a.id<<5)+1 AS id,a.tenant_id,a.warehouse_id,a.wave_id,'MISSING_PICK_TASK'::text AS code,'allocation'::text AS entity_type,
           a.id AS reference_id,'Active committed allocation lacks a pick task.'::text AS detail,a.created_at AS observed_at,a.correlation_id
      FROM picking.effective_allocation a WHERE a.active AND a.committed_quantity>0 AND NOT EXISTS (
        SELECT 1 FROM wave.pick_detail p JOIN task.work_task t ON t.id=p.task_id WHERE p.allocation_id=a.id AND t.task_type='PICK')
    UNION ALL
    SELECT (p.id<<5)+2,p.tenant_id,p.warehouse_id,p.wave_id,'STUCK_TASK_DEPENDENCY','work_task',t.id,
           'A blocked pick has no usable outstanding prerequisite.',p.created_at,p.correlation_id
      FROM wave.pick_detail p JOIN task.work_task t ON t.id=p.task_id
     WHERE t.status='BLOCKED' AND (NOT EXISTS (
        SELECT 1 FROM task.execution_dependency d JOIN task.work_task pre ON pre.id=d.prerequisite_id
        WHERE d.task_id=t.id AND d.cancelled_at IS NULL AND pre.status IN ('READY','ASSIGNED','IN_PROGRESS','HELD'))
        OR EXISTS (SELECT 1 FROM wave.allocation_result a JOIN inventory.reservation r ON r.id=a.reservation_id
                    WHERE a.id=p.allocation_id AND (r.status<>'ACTIVE' OR r.expires_at<=statement_timestamp())))
    UNION ALL
    SELECT (r.id<<5)+3,r.tenant_id,r.warehouse_id,r.wave_id,'UNFULFILLED_REPLENISHMENT','replenishment',r.id,
           'Replenishment stock has no recorded arrival.',r.created_at,r.correlation_id
      FROM replenishment.request r WHERE r.status<>'CANCELLED' AND NOT EXISTS (
        SELECT 1 FROM replenishment.confirmation c WHERE c.request_id=r.id)
    UNION ALL
    SELECT (a.id<<5)+4,a.tenant_id,a.warehouse_id,a.wave_id,'INVALID_RESERVATION','allocation',a.id,
           'Open committed demand has no valid reservation for the outstanding quantity.',a.created_at,a.correlation_id
      FROM picking.effective_allocation a LEFT JOIN inventory.reservation r ON r.id=a.reservation_id
      LEFT JOIN pick_totals p ON p.allocation_id=a.id
     WHERE a.active AND a.committed_quantity>COALESCE(p.quantity,0)
       AND (r.id IS NULL OR r.status<>'ACTIVE' OR r.expires_at<=statement_timestamp()
            OR r.remaining_quantity<>a.committed_quantity-COALESCE(p.quantity,0))
    UNION ALL
    SELECT (s.id<<5)+5,s.tenant_id,s.warehouse_id,s.wave_id,'SHORT_PICK_DISCREPANCY','short_pick',s.id,
           concat(s.reason,': ',s.description),s.created_at,s.correlation_id
      FROM picking.short_pick s WHERE s.status='OPEN'
    UNION ALL
    SELECT (a.id<<5)+6,a.tenant_id,a.warehouse_id,a.wave_id,'PICK_ALLOCATION_MISMATCH','allocation',a.id,
           'Pick confirmations differ from reservation consumption or exceed commitment.',a.created_at,a.correlation_id
      FROM picking.effective_allocation a JOIN inventory.reservation r ON r.id=a.reservation_id
      LEFT JOIN pick_totals p ON p.allocation_id=a.id
     WHERE a.active AND (COALESCE(p.quantity,0)<>r.consumed_quantity OR COALESCE(p.quantity,0)>a.committed_quantity)
    UNION ALL
    SELECT (p.id<<5)+7,p.tenant_id,p.warehouse_id,p.wave_id,'PACK_PICK_MISMATCH','pick_confirmation',p.id,
           'Packed units exceed picking or the tote has a different unpacked quantity.',p.created_at,p.correlation_id
      FROM picking.effective_confirmation p LEFT JOIN pack_totals totals ON totals.pick_confirmation_id=p.id
      LEFT JOIN inventory.inventory_balance stock ON stock.id=p.destination_balance_id
     WHERE COALESCE(totals.quantity,0)>p.quantity OR stock.quantity IS DISTINCT FROM p.quantity-COALESCE(totals.quantity,0)
    UNION ALL
    SELECT (c.id<<5)+8,c.tenant_id,c.warehouse_id,p.wave_id,'INVALID_CARTON_CONTENT','carton_content',c.id,
           'Packed stock quantity, status or location differs from the carton.',c.created_at,c.correlation_id
      FROM packing.effective_content c JOIN packing.carton b ON b.id=c.carton_id
      JOIN picking.confirmation p ON p.id=c.pick_confirmation_id
      JOIN wave.allocation_result a ON a.id=p.allocation_id
      LEFT JOIN inventory.inventory_balance stock ON stock.id=c.balance_id
      LEFT JOIN inventory.lpn_detail d ON d.id=stock.detail_id
     WHERE stock.status IS DISTINCT FROM 'OUTBOUND' OR stock.quantity IS DISTINCT FROM c.quantity
       OR stock.location_id IS DISTINCT FROM b.location_id OR d.lpn_id IS DISTINCT FROM b.lpn_id OR a.order_id<>b.order_id
    UNION ALL
    SELECT (b.id<<5)+9,b.tenant_id,b.warehouse_id,w.wave_id,'CARTON_CLOSURE_FAILURE','carton',b.id,
           'A sealed or staged carton has no verified content or has an invalid gross weight.',b.created_at,b.correlation_id
      FROM packing.carton b JOIN packing.carton_type t ON t.id=b.carton_type_id
      LEFT JOIN wave.order_commitment w ON w.order_id=b.order_id AND w.active
     WHERE b.status IN ('SEALED','STAGED') AND (b.measured_weight_g>t.max_gross_g OR NOT EXISTS (
        SELECT 1 FROM packing.effective_content c WHERE c.carton_id=b.id))
    UNION ALL
    SELECT (b.id<<5)+10,b.tenant_id,b.warehouse_id,w.wave_id,'MISSING_LABEL','carton',b.id,
           'The carton has no initial internal label record.',b.created_at,b.correlation_id
      FROM packing.carton b LEFT JOIN wave.order_commitment w ON w.order_id=b.order_id AND w.active
     WHERE b.status IN ('SEALED','STAGED') AND NOT EXISTS (
        SELECT 1 FROM packing.label_request r JOIN packing.label_generation g ON g.request_id=r.id AND g.action='GENERATE' WHERE r.carton_id=b.id)
    UNION ALL
    SELECT (b.id<<5)+11,b.tenant_id,b.warehouse_id,w.wave_id,'MISSING_STAGING_CONFIRMATION','carton',b.id,
           'A staged carton has no completed staging record.',b.created_at,b.correlation_id
      FROM packing.carton b LEFT JOIN wave.order_commitment w ON w.order_id=b.order_id AND w.active
     WHERE b.status='STAGED' AND NOT EXISTS (
        SELECT 1 FROM packing.staging_assignment s JOIN packing.staging_confirmation c ON c.assignment_id=s.id
         WHERE s.carton_id=b.id AND s.status='CONFIRMED' AND s.destination_location_id=b.location_id AND s.quantity=c.quantity)
    UNION ALL
    SELECT (w.id<<5)+12,w.tenant_id,w.warehouse_id,w.id,'INCONSISTENT_WAVE_COUNTERS','wave',w.id,
           'Fulfillment counters or staged quantities disagree with execution evidence.',w.observed_at,w.correlation_id
      FROM wave.execution_progress w LEFT JOIN counters c ON c.wave_id=w.id
     WHERE w.wave_status='RELEASED' AND (w.allocated_quantity<>COALESCE(c.allocated_quantity,0)
        OR w.picked_quantity<>COALESCE(c.picked_quantity,0) OR w.packed_quantity<>COALESCE(c.packed_quantity,0)
        OR w.staged_quantity>w.packed_quantity)
    UNION ALL
    SELECT (e.id<<5)+e.namespace,e.tenant_id,e.warehouse_id,e.wave_id,'MISSING_EXECUTION_EVENT',e.entity,e.id,
           'Missing event '||e.expected,e.created_at,e.correlation_id
      FROM confirmed_events e WHERE NOT EXISTS (
        SELECT 1 FROM event.outbox_event x WHERE x.tenant_id=e.tenant_id AND x.warehouse_id=e.warehouse_id
         AND x.aggregate_id=e.id AND x.aggregate_type=e.entity AND x.event_type=e.expected AND x.correlation_id=e.correlation_id)
)
SELECT * FROM facts;
