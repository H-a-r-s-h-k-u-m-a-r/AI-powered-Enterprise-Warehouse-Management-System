CREATE VIEW shipping.shipment_progress AS
SELECT s.*,l.load_id,c.id AS confirmation_id,c.created_at AS confirmed_at,partner.code AS carrier_code,
       COALESCE(t.planned_quantity,0) AS staged_quantity,COALESCE(t.loaded_quantity,0) AS loaded_quantity,
       COALESCE(t.shipped_quantity,0) AS shipped_quantity
FROM shipping.shipment s JOIN master.carrier_master partner ON partner.id=s.carrier_id
LEFT JOIN loading.load_shipment l ON l.shipment_id=s.id AND l.active
LEFT JOIN shipping.confirmation c ON c.shipment_id=s.id
LEFT JOIN LATERAL (
    SELECT sum(sl.quantity) AS planned_quantity,
           sum(sl.quantity) FILTER (WHERE a.status IN ('LOADED','SHIPPED')) AS loaded_quantity,
           sum(sl.quantity) FILTER (WHERE proof.id IS NOT NULL AND s.status='CONFIRMED') AS shipped_quantity
      FROM shipping.shipment_line sl JOIN shipping.shipment_carton sc ON sc.id=sl.membership_id AND sc.active
      LEFT JOIN loading.assignment a ON a.membership_id=sc.id AND a.status<>'REMOVED'
      LEFT JOIN shipping.confirmation_line proof ON proof.shipment_line_id=sl.id
     WHERE sl.shipment_id=s.id
) t ON true;

CREATE VIEW loading.load_progress AS
SELECT l.*,trailer.code AS trailer_code,dock.code AS dock_code,slot.starts_at,slot.ends_at,
       COALESCE(a.staged_quantity,0) AS staged_quantity,COALESCE(a.loaded_quantity,0) AS loaded_quantity,
       COALESCE(a.shipped_quantity,0) AS shipped_quantity,
       COALESCE(verified.loaded_quantity,0) AS verified_quantity,verified.id AS verification_id,verified.passed
FROM loading.load_header l
JOIN yard.trailer_visit visit ON visit.id=l.visit_id JOIN yard.trailer trailer ON trailer.id=visit.trailer_id
JOIN inbound.dock_appointment slot ON slot.id=l.appointment_id JOIN facility.location_master dock ON dock.id=slot.dock_location_id
LEFT JOIN LATERAL (
    SELECT sum(quantity) AS staged_quantity,sum(quantity) FILTER (WHERE status IN ('LOADED','SHIPPED')) AS loaded_quantity,
           sum(quantity) FILTER (WHERE status='SHIPPED') AS shipped_quantity
    FROM loading.assignment a WHERE a.load_id=l.id AND a.status<>'REMOVED'
) a ON true
LEFT JOIN LATERAL (
    SELECT v.* FROM loading.verification v
    WHERE v.load_id=l.id AND ((l.status='OPEN' AND v.load_version=l.version)
       OR (l.status IN ('CLOSED','DISPATCHED') AND EXISTS (
            SELECT 1 FROM loading.current_closure c WHERE c.load_id=l.id AND c.verification_id=v.id
               AND c.load_version=l.version-CASE WHEN l.status='DISPATCHED' THEN 1 ELSE 0 END)))
    ORDER BY v.id DESC LIMIT 1
) verified ON true;

CREATE VIEW shipping.order_progress AS
SELECT o.id,o.tenant_id,o.warehouse_id,o.code,o.status AS order_status,o.requested_ship_date,o.late_ship_date,o.version,
       f.ordered_quantity,f.cancelled_quantity,f.split_quantity,f.shipped_quantity,f.outstanding_quantity,
       COALESCE(b.backordered_quantity,0) AS backordered_quantity,
       CASE WHEN f.outstanding_quantity=0 AND f.shipped_quantity>0 THEN 'SHIPPED'
            WHEN f.shipped_quantity>0 THEN 'PARTIALLY_SHIPPED' ELSE o.status END AS status
FROM outbound.outbound_order o
JOIN LATERAL (
    SELECT sum(ordered_quantity) AS ordered_quantity,sum(cancelled_quantity) AS cancelled_quantity,sum(split_quantity) AS split_quantity,
           sum(shipped_quantity) AS shipped_quantity,
           sum(ordered_quantity-cancelled_quantity-split_quantity-shipped_quantity) AS outstanding_quantity
    FROM outbound.order_fulfillment WHERE order_id=o.id
) f ON true
LEFT JOIN LATERAL (SELECT sum(quantity) AS backordered_quantity FROM outbound.order_backorder WHERE order_id=o.id AND status='OPEN') b ON true;

CREATE VIEW shipping.finding AS
WITH shipped AS (
    SELECT line.line_id,sum(proof.quantity) AS quantity
    FROM shipping.confirmation_line proof JOIN shipping.shipment_line line ON line.id=proof.shipment_line_id
    JOIN shipping.confirmation c ON c.id=proof.confirmation_id JOIN shipping.shipment s ON s.id=c.shipment_id AND s.status='CONFIRMED'
    GROUP BY line.line_id
), facts AS (
    SELECT (m.id<<5)+1 AS id,m.tenant_id,m.warehouse_id,m.shipment_id,NULL::bigint AS load_id,'MISSING_STAGED_CARTON'::text AS code,
           'carton'::text AS entity_type,m.carton_id AS reference_id,
           'The shipment carton lacks confirmed staging or a usable carton state.'::text AS detail,m.created_at AS observed_at,m.correlation_id
    FROM shipping.shipment_carton m JOIN packing.carton b ON b.id=m.carton_id
    WHERE m.active AND (b.status NOT IN ('STAGED','LOADED','SHIPPED') OR NOT EXISTS (
        SELECT 1 FROM packing.staging_assignment s JOIN packing.staging_confirmation c ON c.assignment_id=s.id
         WHERE s.carton_id=b.id AND s.status='CONFIRMED' AND c.quantity=s.quantity))
    UNION ALL
    SELECT (min(a.id)<<5)+2,a.tenant_id,a.warehouse_id,NULL,NULL,'MULTIPLE_ACTIVE_LOADS','carton',a.carton_id,
           'Multiple active load assignments reference one carton.',min(a.created_at),NULL
    FROM loading.assignment a WHERE a.status<>'REMOVED' GROUP BY a.tenant_id,a.warehouse_id,a.carton_id HAVING count(DISTINCT a.load_id)>1
    UNION ALL
    SELECT (a.id<<5)+3,a.tenant_id,a.warehouse_id,a.shipment_id,a.load_id,'INCOMPLETE_LOADING','load_assignment',a.id,
           'An assigned carton is still staged or has no accepted load scan.',a.created_at,a.correlation_id
    FROM loading.assignment a JOIN loading.load_header h ON h.id=a.load_id AND h.status IN ('OPEN','CLOSED')
    WHERE a.status<>'REMOVED' AND (a.status IN ('ASSIGNED','UNLOADED') OR NOT EXISTS (
        SELECT 1 FROM loading.scan scan WHERE scan.assignment_id=a.id AND scan.accepted AND scan.action='LOAD'))
    UNION ALL
    SELECT (h.id<<5)+4,h.tenant_id,h.warehouse_id,NULL,h.id,'TRAILER_CLOSURE_FAILURE','load',h.id,
           'The closed load lacks current matching verification and closure evidence.',h.created_at,h.correlation_id
    FROM loading.load_header h WHERE h.status IN ('CLOSED','DISPATCHED') AND NOT EXISTS (
        SELECT 1 FROM loading.current_closure c JOIN loading.verification v ON v.id=c.verification_id AND v.passed AND v.load_id=c.load_id
        WHERE c.load_id=h.id AND c.load_version=h.version-CASE WHEN h.status='DISPATCHED' THEN 1 ELSE 0 END AND v.load_version+1=c.load_version)
    UNION ALL
    SELECT (s.id<<5)+5,s.tenant_id,s.warehouse_id,s.id,l.id,'MISSING_SHIPMENT_CONFIRMATION','shipment',s.id,
           'A closed load shipment is awaiting its stock-deduction confirmation.',s.created_at,s.correlation_id
    FROM shipping.shipment s JOIN loading.load_shipment m ON m.shipment_id=s.id AND m.active
    JOIN loading.load_header l ON l.id=m.load_id AND l.status IN ('CLOSED','DISPATCHED')
    WHERE NOT EXISTS (SELECT 1 FROM shipping.confirmation c WHERE c.shipment_id=s.id AND s.status='CONFIRMED')
    UNION ALL
    SELECT (f.id<<5)+6,f.tenant_id,f.warehouse_id,NULL,NULL,'SHIPPED_WITHOUT_DEDUCTION','order_line',f.line_id,
           'The shipped counter exceeds the matched negatively signed inventory evidence.',f.updated_at,NULL
    FROM outbound.order_fulfillment f WHERE f.shipped_quantity>COALESCE((
        SELECT sum(-tx.stock_delta) FROM shipping.confirmation_line c JOIN shipping.shipment_line s ON s.id=c.shipment_line_id
        JOIN inventory.inventory_transaction tx ON tx.id=c.ledger_transaction_id AND tx.action='SHIP'
        WHERE s.line_id=f.line_id AND tx.balance_id=s.balance_id AND tx.stock_delta=-c.quantity),0)
    UNION ALL
    SELECT (tx.id<<5)+7,tx.tenant_id,tx.warehouse_id,NULL,NULL,'DEDUCTION_WITHOUT_CONFIRMATION','inventory_transaction',tx.id,
           'A SHIP deduction has no matching confirmed shipment and carton content proof.',tx.created_at,tx.correlation_id
    FROM inventory.inventory_transaction tx WHERE tx.action='SHIP' AND NOT EXISTS (
        SELECT 1 FROM shipping.confirmation_line p JOIN shipping.confirmation c ON c.id=p.confirmation_id AND c.id=tx.reference_id
        JOIN shipping.shipment s ON s.id=c.shipment_id AND s.status='CONFIRMED'
        WHERE p.ledger_transaction_id=tx.id AND p.quantity=-tx.stock_delta)
    UNION ALL
    SELECT (r.id<<5)+8,r.tenant_id,r.warehouse_id,NULL,NULL,'OUTSTANDING_RESERVATION_AFTER_SHIP','reservation',r.id,
           'A completed allocation still has an active reservation.',r.created_at,a.correlation_id
    FROM inventory.reservation r JOIN picking.effective_allocation a ON a.reservation_id=r.id AND a.active
    WHERE r.status='ACTIVE' AND a.committed_quantity>0 AND a.committed_quantity<=COALESCE((
        SELECT sum(c.quantity) FROM shipping.confirmation_line c JOIN shipping.shipment_line s ON s.id=c.shipment_line_id
        WHERE s.allocation_id=a.id),0)
    UNION ALL
    SELECT (f.id<<5)+9,f.tenant_id,f.warehouse_id,NULL,NULL,'INCONSISTENT_FULFILLMENT','order_line',f.line_id,
           'The shipped counter differs from confirmed shipment lines or exceeds packed units.',f.updated_at,NULL
    FROM outbound.order_fulfillment f LEFT JOIN shipped s ON s.line_id=f.line_id
    WHERE f.shipped_quantity<>COALESCE(s.quantity,0) OR f.shipped_quantity>f.packed_quantity
    UNION ALL
    SELECT (w.id<<5)+10,w.tenant_id,w.warehouse_id,NULL,NULL,'INCOMPLETE_WAVE_EXECUTION','wave',w.id,
           'The wave state and remaining committed stock or reservations disagree.',w.updated_at,w.correlation_id
    FROM wave.wave_header w WHERE w.status IN ('RELEASED','COMPLETED') AND (
       (w.status='COMPLETED' AND EXISTS (SELECT 1 FROM wave.order_commitment k WHERE k.wave_id=w.id AND k.active))
       OR EXISTS (
        SELECT 1 FROM picking.effective_allocation a LEFT JOIN inventory.reservation r ON r.id=a.reservation_id
        WHERE a.wave_id=w.id AND a.active AND w.status='COMPLETED'
           AND (r.status='ACTIVE' OR a.committed_quantity>COALESCE((SELECT sum(c.quantity) FROM shipping.confirmation_line c
               JOIN shipping.shipment_line line ON line.id=c.shipment_line_id WHERE line.allocation_id=a.id),0))))
    UNION ALL
    SELECT (c.id<<5)+11,c.tenant_id,c.warehouse_id,c.shipment_id,c.load_id,'MISSING_SHIPMENT_OUTBOX','shipment_confirmation',c.id,
           'The confirmed shipment lacks its correlated shipment.confirmed event.',c.created_at,c.correlation_id
    FROM shipping.confirmation c JOIN shipping.shipment s ON s.id=c.shipment_id AND s.status='CONFIRMED'
    WHERE NOT EXISTS (SELECT 1 FROM event.outbox_event o WHERE o.tenant_id=c.tenant_id AND o.warehouse_id=c.warehouse_id
       AND o.event_type='shipment.confirmed' AND o.aggregate_id=c.shipment_id AND o.correlation_id=c.correlation_id)
    UNION ALL
    SELECT (c.id<<5)+12,c.tenant_id,c.warehouse_id,c.shipment_id,c.load_id,'CONFIRMED_WITHOUT_DISPATCH','shipment_confirmation',c.id,
           'Confirmed warehouse stock deduction has no recorded gate departure.',c.created_at,c.correlation_id
    FROM shipping.confirmation c JOIN shipping.shipment s ON s.id=c.shipment_id AND s.status='CONFIRMED'
    WHERE NOT EXISTS (SELECT 1 FROM transport.dispatch d WHERE d.load_id=c.load_id)
    UNION ALL
    SELECT (v.id<<5)+13,v.tenant_id,v.warehouse_id,NULL,v.load_id,'TRAILER_CLOSURE_FAILURE','load_verification',v.id,
           'The current verification found unresolved mandatory closure conditions.',v.created_at,v.correlation_id
    FROM loading.verification v JOIN loading.load_header h ON h.id=v.load_id AND h.status='OPEN' AND h.version=v.load_version
    WHERE NOT v.passed AND NOT EXISTS (SELECT 1 FROM loading.verification later WHERE later.load_id=v.load_id AND later.id>v.id)
)
SELECT * FROM facts;
GRANT SELECT ON shipping.shipment_progress,loading.load_progress,shipping.order_progress,shipping.finding TO warehouse_runtime;

-- Execution projections retain historical staging and accept zero stock after a shipment.
CREATE OR REPLACE VIEW wave.execution_progress AS
WITH allocations AS (
    SELECT wave_id,COALESCE(sum(committed_quantity) FILTER (WHERE active),0) AS allocated_quantity
    FROM picking.effective_allocation GROUP BY wave_id
), picks AS (
    SELECT wave_id,sum(quantity) AS picked_quantity,max(created_at) AS observed_at
    FROM picking.effective_confirmation GROUP BY wave_id
), boxes AS (
    SELECT p.wave_id,sum(c.quantity) AS packed_quantity,
           COALESCE(sum(c.quantity) FILTER (WHERE b.status IN ('STAGED','LOADED','SHIPPED')),0) AS staged_quantity,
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
       WHEN started_tasks>0 THEN 'PICKING_IN_PROGRESS' ELSE 'RELEASED' END AS status,
       (SELECT COALESCE(sum(c.quantity),0) FROM shipping.confirmation_line c JOIN shipping.shipment_line s ON s.id=c.shipment_line_id
        JOIN shipping.confirmation proof ON proof.id=c.confirmation_id JOIN shipping.shipment sh ON sh.id=proof.shipment_id AND sh.status='CONFIRMED'
        WHERE s.wave_id=facts.id) AS shipped_quantity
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
