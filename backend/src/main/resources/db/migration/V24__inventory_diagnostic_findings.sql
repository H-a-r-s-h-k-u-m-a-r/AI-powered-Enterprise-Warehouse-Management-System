CREATE VIEW inventory.diagnostic_finding AS
WITH durable AS (
    SELECT tenant_id,warehouse_id,id AS entity_id,'inventory_adjustment' AS entity_type,'inventory.adjusted' AS expected,
        executed_at AS observed_at,reason_code_id,7 AS tag,'inventory.read' AS permission
      FROM inventory.adjustment WHERE status='EXECUTED'
    UNION ALL SELECT tenant_id,warehouse_id,id,'inventory_movement','inventory.moved',(SELECT max(h.created_at) FROM inventory.movement_history h WHERE h.movement_id=movement_request.id AND h.status='CONFIRMED'),NULL,8,'inventory.read'
      FROM inventory.movement_request WHERE status='CONFIRMED'
    UNION ALL SELECT tenant_id,warehouse_id,id,'inventory_count','inventory.count.completed',closed_at,NULL,9,'inventory.count'
      FROM inventory.count_plan WHERE status='COMPLETED'
    UNION ALL SELECT tenant_id,warehouse_id,id,'inventory_reconciliation','inventory.reconciliation.completed',created_at,NULL,10,'inventory.reconcile'
      FROM inventory.reconciliation_session
)
SELECT (p.id<<4)+1 AS id, p.tenant_id,p.warehouse_id,p.id AS entity_id,'balance'::text AS entity_type,
       'BALANCE_INCONSISTENCY'::text AS kind,p.lpn_code::text AS reference,'Commitments and held stock exceed physical stock.'::text AS detail,
       latest.correlation_id,COALESCE(latest.created_at,p.received_at) AS observed_at,NULL::bigint AS reason_code_id,'inventory.read'::text AS permission
  FROM inventory.position p
  LEFT JOIN LATERAL (SELECT correlation_id,created_at FROM inventory.inventory_transaction t WHERE t.balance_id=p.id ORDER BY t.id DESC LIMIT 1) latest ON true
 WHERE p.reserved_quantity+p.held_quantity>p.quantity
UNION ALL
SELECT (p.id<<4)+2,p.tenant_id,p.warehouse_id,p.id,'balance','LEDGER_BALANCE_MISMATCH',p.lpn_code,
       'Current quantity differs from the sum of signed ledger entries.',l.correlation_id,COALESCE(l.created_at,p.received_at),NULL,'inventory.read'
  FROM inventory.position p
  LEFT JOIN LATERAL (SELECT sum(stock_delta) AS qty FROM inventory.inventory_transaction WHERE balance_id=p.id) totals ON true
  LEFT JOIN LATERAL (SELECT correlation_id,created_at FROM inventory.inventory_transaction WHERE balance_id=p.id ORDER BY id DESC LIMIT 1) l ON true
 WHERE p.quantity<>COALESCE(totals.qty,0)
UNION ALL
SELECT (r.id<<4)+3,r.tenant_id,r.warehouse_id,r.id,'reservation','ORPHANED_RESERVATION',COALESCE(d.business_reference,r.demand_id::text),
       'The active reservation has missing or mismatched demand or balance records.',h.correlation_id,r.created_at,NULL,'inventory.read'
  FROM inventory.reservation r LEFT JOIN inventory.demand_reference d ON d.id=r.demand_id
       LEFT JOIN inventory.position p ON p.id=r.balance_id
       LEFT JOIN LATERAL (SELECT correlation_id FROM inventory.reservation_history WHERE reservation_id=r.id ORDER BY id DESC LIMIT 1) h ON true
 WHERE r.status='ACTIVE' AND (d.id IS NULL OR p.id IS NULL OR r.item_id<>d.item_id OR r.item_id<>p.item_id
     OR r.warehouse_id<>p.warehouse_id OR r.tenant_id<>p.tenant_id)
UNION ALL
SELECT (r.id<<4)+4,r.tenant_id,r.warehouse_id,r.id,'reservation','STALE_RESERVATION',d.business_reference,
       'The reservation expiry elapsed and its terminal history entry is pending.',h.correlation_id,r.expires_at,NULL,'inventory.read'
  FROM inventory.reservation r JOIN inventory.demand_reference d ON d.id=r.demand_id
       LEFT JOIN LATERAL (SELECT correlation_id FROM inventory.reservation_history WHERE reservation_id=r.id ORDER BY id DESC LIMIT 1) h ON true
 WHERE r.status='ACTIVE' AND r.expires_at<=statement_timestamp()
UNION ALL
SELECT (h.id<<4)+5,h.tenant_id,h.warehouse_id,h.id,'hold','ACTIVE_HOLD',p.lpn_code,
       h.reason,COALESCE(hh.correlation_id,t.correlation_id),h.created_at,h.reason_code_id,'inventory.read'
  FROM inventory.inventory_hold h JOIN inventory.position p ON p.id=h.balance_id
       LEFT JOIN LATERAL (SELECT correlation_id FROM inventory.hold_history WHERE hold_id=h.id ORDER BY id DESC LIMIT 1) hh ON true
       LEFT JOIN LATERAL (SELECT correlation_id FROM inventory.inventory_transaction WHERE balance_id=p.id ORDER BY id DESC LIMIT 1) t ON true
 WHERE h.released_at IS NULL
UNION ALL
SELECT (p.id<<4)+6,p.tenant_id,p.warehouse_id,p.id,'balance','EXPIRED_INVENTORY',p.lot_code,
       'An expired lot has positive physical stock.',t.correlation_id,p.expiration_date::timestamp AT TIME ZONE 'UTC',NULL,'inventory.read'
  FROM inventory.expiry_alert p
       LEFT JOIN LATERAL (SELECT correlation_id FROM inventory.inventory_transaction WHERE balance_id=p.id ORDER BY id DESC LIMIT 1) t ON true
 WHERE p.expiry_status='EXPIRED'
UNION ALL
SELECT (d.entity_id<<4)+d.tag,d.tenant_id,d.warehouse_id,d.entity_id,d.entity_type,'MISSING_CONFIRMATION_EVENT',d.entity_id::text,
       d.expected,a.correlation_id,d.observed_at,d.reason_code_id,d.permission
  FROM durable d LEFT JOIN LATERAL (SELECT correlation_id FROM audit.audit_event a
    WHERE a.tenant_id=d.tenant_id AND a.warehouse_id=d.warehouse_id AND a.entity_type=d.entity_type AND a.entity_id=d.entity_id
     ORDER BY occurred_at DESC,id DESC LIMIT 1) a ON true
 WHERE NOT EXISTS (SELECT 1 FROM event.outbox_event e WHERE e.tenant_id=d.tenant_id AND e.warehouse_id=d.warehouse_id
    AND e.aggregate_type=d.entity_type AND e.aggregate_id=d.entity_id AND e.event_type=d.expected)
UNION ALL
SELECT (v.id<<4)+11,v.tenant_id,v.warehouse_id,v.id,'count_variance','UNRESOLVED_VARIANCE',c.code,
       'A blind count variance needs independent review.',r.correlation_id,r.created_at,NULL,'inventory.approve'
  FROM inventory.count_variance v JOIN inventory.count_result r ON r.id=v.result_id
       JOIN inventory.count_task t ON t.id=v.task_id JOIN inventory.count_plan c ON c.id=t.plan_id
 WHERE v.status='OPEN'
UNION ALL
SELECT (i.id<<4)+12,i.tenant_id,i.warehouse_id,i.id,'reconciliation_detail','RECONCILIATION_DIFFERENCE',s.control_reference,
       i.kind,s.correlation_id,i.created_at,NULL,'inventory.reconcile'
  FROM inventory.reconciliation_detail i JOIN inventory.reconciliation_session s ON s.id=i.session_id
 WHERE s.status='REVIEW';

GRANT SELECT ON inventory.diagnostic_finding TO warehouse_runtime;
