-- psql -v tenant_id=<id> -v warehouse_id=<id> -f docs/shipping-diagnostics.sql
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SET LOCAL statement_timeout = '5s';

SELECT f.code,f.entity_type,f.reference_id,f.shipment_id,s.code AS shipment_code,
       f.load_id,l.code AS load_code,f.detail,f.observed_at,f.correlation_id
FROM shipping.finding f
LEFT JOIN shipping.shipment s ON (s.tenant_id,s.warehouse_id,s.id)=(f.tenant_id,f.warehouse_id,f.shipment_id)
LEFT JOIN loading.load_header l ON (l.tenant_id,l.warehouse_id,l.id)=(f.tenant_id,f.warehouse_id,f.load_id)
WHERE f.tenant_id=:'tenant_id'::bigint AND f.warehouse_id=:'warehouse_id'::bigint
ORDER BY f.observed_at DESC,f.id DESC
LIMIT 100;

SELECT s.code AS shipment_code,s.policy_revision,s.outbound_revision,c.id AS confirmation_id,
       cl.shipment_line_id,cl.quantity,tx.id AS transaction_id,tx.stock_delta,c.created_at,c.correlation_id,
       EXISTS (SELECT 1 FROM event.outbox_event e WHERE e.tenant_id=c.tenant_id AND e.warehouse_id=c.warehouse_id
           AND e.aggregate_id=c.shipment_id AND e.event_type='shipment.confirmed' AND e.correlation_id=c.correlation_id) AS outbox_present
FROM shipping.confirmation c
JOIN shipping.shipment s ON (s.tenant_id,s.warehouse_id,s.id)=(c.tenant_id,c.warehouse_id,c.shipment_id)
JOIN shipping.confirmation_line cl ON (cl.tenant_id,cl.warehouse_id,cl.confirmation_id)=(c.tenant_id,c.warehouse_id,c.id)
LEFT JOIN inventory.inventory_transaction tx ON (tx.tenant_id,tx.warehouse_id,tx.id)=(cl.tenant_id,cl.warehouse_id,cl.ledger_transaction_id)
WHERE c.tenant_id=:'tenant_id'::bigint AND c.warehouse_id=:'warehouse_id'::bigint
ORDER BY c.created_at DESC,c.id DESC,cl.id
LIMIT 100;

COMMIT;
