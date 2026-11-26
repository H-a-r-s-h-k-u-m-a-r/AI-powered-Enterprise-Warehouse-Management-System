CREATE VIEW inbound.diagnostic_fact AS
SELECT a.id, a.tenant_id, a.warehouse_id, 'MISSING_ASN_RECEIPT'::text AS kind, 'asn'::text AS entity_type,
       a.code AS reference, 'Overdue ASN has no received quantity.'::text AS detail, a.created_at AS observed_at
  FROM inbound.asn a
 WHERE a.status IN ('OPEN','PARTIAL') AND a.expected_date < (now() AT TIME ZONE 'UTC')::date
   AND NOT EXISTS (SELECT 1 FROM inbound.receipt_line line WHERE line.asn_id = a.id)
UNION ALL
SELECT e.id, e.tenant_id, e.warehouse_id, 'RECEIVING_QUANTITY_DISCREPANCY', 'receipt_exception',
       e.receipt_id::text, e.detail, e.created_at
  FROM inbound.receipt_exception e WHERE e.status = 'OPEN' AND e.kind IN ('UNDER_RECEIPT','OVER_RECEIPT')
UNION ALL
SELECT r.id, r.tenant_id, r.warehouse_id, 'STUCK_RECEIVING', 'receipt', r.code,
       'An open receipt has been idle longer than the requested observation window.',
       COALESCE((SELECT max(line.created_at) FROM inbound.receipt_line line WHERE line.receipt_id = r.id), r.created_at)
  FROM inbound.receipt r WHERE r.status IN ('OPEN','PARTIAL')
UNION ALL
SELECT b.id, b.tenant_id, b.warehouse_id, 'MISSING_PUTAWAY_TASK', 'inventory_balance', lpn.code,
       'Available stock remains at receiving without an active putaway reservation.', b.created_at
  FROM inventory.inventory_balance b JOIN config.location_profile p ON p.location_id = b.location_id
  JOIN inventory.lpn_detail d ON d.id = b.detail_id
  JOIN inventory.inventory_lpn lpn ON lpn.id = d.lpn_id
 WHERE b.status = 'AVAILABLE' AND p.kind = 'RECEIVING'
   AND NOT EXISTS (SELECT 1 FROM putaway.putaway_assignment assignment WHERE assignment.balance_id = b.id AND assignment.active)
UNION ALL
SELECT p.id, p.tenant_id, p.warehouse_id, 'NO_ELIGIBLE_LOCATION', 'putaway_request', p.balance_id::text,
       'The most recent plan found no storage location that satisfied the rules.', p.created_at
  FROM putaway.putaway_request p WHERE p.status = 'NO_LOCATION'
UNION ALL
SELECT b.id, b.tenant_id, b.warehouse_id, 'QUARANTINED_INVENTORY', 'inventory_balance', lpn.code,
       'This stock has a pending quality decision.', b.created_at
  FROM inventory.inventory_balance b JOIN inventory.lpn_detail d ON d.id = b.detail_id
  JOIN inventory.inventory_lpn lpn ON lpn.id = d.lpn_id WHERE b.status = 'QUARANTINE'
UNION ALL
SELECT r.id, r.tenant_id, r.warehouse_id, 'MISSING_RECEIPT_CONFIRMATION', 'receipt', r.code,
       'A completed receipt is missing its confirmation or durable event.', r.created_at
  FROM inbound.receipt r WHERE r.status = 'COMPLETED'
   AND (NOT EXISTS (SELECT 1 FROM inbound.receipt_confirmation c WHERE c.receipt_id = r.id)
        OR NOT EXISTS (SELECT 1 FROM event.outbox_event o WHERE o.aggregate_id = r.id
          AND o.tenant_id = r.tenant_id AND o.warehouse_id = r.warehouse_id AND o.event_type = 'receipt.completed'));

CREATE INDEX receipt_line_asn_idx ON inbound.receipt_line (asn_id);
CREATE INDEX outbox_aggregate_idx ON event.outbox_event (tenant_id, warehouse_id, event_type, aggregate_id);
GRANT SELECT ON inbound.diagnostic_fact TO warehouse_runtime;
