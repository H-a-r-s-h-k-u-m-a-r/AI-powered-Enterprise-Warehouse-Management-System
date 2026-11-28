-- Fulfillment counters are cumulative across waves. Compare them to the same
-- cumulative evidence while retaining each relevant wave as the diagnostic context.
CREATE OR REPLACE VIEW task.execution_finding AS
WITH pick_totals AS (
    SELECT allocation_id,sum(quantity) AS quantity FROM picking.effective_confirmation GROUP BY allocation_id
), pack_totals AS (
    SELECT pick_confirmation_id,sum(quantity) AS quantity FROM packing.effective_content GROUP BY pick_confirmation_id
), fulfillment AS (
    SELECT a.tenant_id,a.warehouse_id,a.line_id,sum(a.committed_quantity) AS allocated_quantity,
           sum(COALESCE(p.quantity,0)) AS picked_quantity
    FROM picking.effective_allocation a LEFT JOIN pick_totals p ON p.allocation_id=a.id
    WHERE a.active GROUP BY a.tenant_id,a.warehouse_id,a.line_id
), packed_lines AS (
    SELECT a.tenant_id,a.warehouse_id,a.line_id,sum(p.quantity) AS packed_quantity
    FROM picking.effective_confirmation c JOIN pack_totals p ON p.pick_confirmation_id=c.id
    JOIN picking.effective_allocation a ON a.id=c.allocation_id AND a.active
    GROUP BY a.tenant_id,a.warehouse_id,a.line_id
), counters AS (
    SELECT a.wave_id,bool_or(f.allocated_quantity<>e.allocated_quantity OR f.picked_quantity<>e.picked_quantity
        OR f.packed_quantity<>COALESCE(p.packed_quantity,0)) AS mismatch
    FROM picking.effective_allocation a
    JOIN outbound.order_fulfillment f ON (f.tenant_id,f.warehouse_id,f.line_id)=(a.tenant_id,a.warehouse_id,a.line_id)
    JOIN fulfillment e ON (e.tenant_id,e.warehouse_id,e.line_id)=(a.tenant_id,a.warehouse_id,a.line_id)
    LEFT JOIN packed_lines p ON (p.tenant_id,p.warehouse_id,p.line_id)=(a.tenant_id,a.warehouse_id,a.line_id)
    WHERE a.active GROUP BY a.wave_id
), confirmed_events AS (
    SELECT p.tenant_id,p.warehouse_id,p.wave_id,p.id,p.correlation_id,p.created_at,'pick_confirmation'::text AS entity,
           'pick.confirmed'::text AS expected,14 AS namespace FROM picking.confirmation p
    UNION ALL
    SELECT p.tenant_id,p.warehouse_id,p.wave_id,c.id,c.correlation_id,c.created_at,'carton_content','carton.packed',15
      FROM packing.carton_content c JOIN picking.confirmation p ON p.id=c.pick_confirmation_id
    UNION ALL
    SELECT DISTINCT s.tenant_id,s.warehouse_id,p.wave_id,s.carton_id,c.correlation_id,c.created_at,'carton','carton.staged',16
      FROM packing.staging_confirmation c JOIN packing.staging_assignment s ON s.id=c.assignment_id
      JOIN packing.effective_content b ON (b.tenant_id,b.warehouse_id,b.carton_id)=(s.tenant_id,s.warehouse_id,s.carton_id)
      JOIN picking.confirmation p ON p.id=b.pick_confirmation_id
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
     WHERE stock.status IS DISTINCT FROM 'OUTBOUND' OR stock.quantity IS DISTINCT FROM CASE WHEN b.status='SHIPPED' THEN 0 ELSE c.quantity END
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
     WHERE b.status IN ('STAGED','LOADED','SHIPPED') AND NOT EXISTS (
        SELECT 1 FROM packing.staging_assignment s JOIN packing.staging_confirmation c ON c.assignment_id=s.id
         WHERE s.carton_id=b.id AND s.status='CONFIRMED' AND s.quantity=c.quantity AND (s.destination_location_id=b.location_id OR EXISTS (
            SELECT 1 FROM loading.assignment a WHERE a.carton_id=b.id AND a.staging_location_id=s.destination_location_id
               AND a.status IN ('LOADED','SHIPPED'))))
    UNION ALL
    SELECT (w.id<<5)+12,w.tenant_id,w.warehouse_id,w.id,'INCONSISTENT_WAVE_COUNTERS','wave',w.id,
           'Fulfillment counters or staged quantities disagree with execution evidence.',w.observed_at,w.correlation_id
      FROM wave.execution_progress w LEFT JOIN counters c ON c.wave_id=w.id
     WHERE w.wave_status='RELEASED' AND (COALESCE(c.mismatch,false) OR w.staged_quantity>w.packed_quantity)
    UNION ALL
    SELECT (e.id<<5)+e.namespace,e.tenant_id,e.warehouse_id,e.wave_id,'MISSING_EXECUTION_EVENT',e.entity,e.id,
           'Missing event '||e.expected,e.created_at,e.correlation_id
      FROM confirmed_events e WHERE NOT EXISTS (
        SELECT 1 FROM event.outbox_event x WHERE x.tenant_id=e.tenant_id AND x.warehouse_id=e.warehouse_id
         AND x.aggregate_id=e.id AND x.aggregate_type=e.entity AND x.event_type=e.expected AND x.correlation_id=e.correlation_id)
)
SELECT * FROM facts;
