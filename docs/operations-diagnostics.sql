-- psql -v tenant_id=<id> -v warehouse_id=<id> -f docs/operations-diagnostics.sql
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SET LOCAL statement_timeout = '5s';

SELECT code,reference_type,reference_id,severity,observed_at,correlation_id
FROM monitoring.operational_finding
WHERE tenant_id=:'tenant_id'::bigint AND warehouse_id=:'warehouse_id'::bigint
ORDER BY observed_at DESC,id DESC LIMIT 100;

SELECT m.id AS message_id,m.external_id,f.transaction_type,f.revision,m.status,a.attempt_number,a.error_code,
       a.business_kind,a.business_id,a.business_correlation_id,m.correlation_id,m.created_at
FROM integration.message m JOIN integration.interface_definition f ON f.id=m.interface_id
LEFT JOIN integration.message_attempt a ON a.message_id=m.id
WHERE m.tenant_id=:'tenant_id'::bigint AND m.warehouse_id=:'warehouse_id'::bigint
ORDER BY m.id DESC,a.id DESC LIMIT 100;

SELECT d.event_id,o.event_type,o.aggregate_id,d.status,d.attempt_count,d.confirmed_at,
       a.http_status,a.error_code,x.external_event_id,p.last_confirmed_event_id,o.correlation_id
FROM event.outbox_delivery d JOIN event.outbox_event o ON o.id=d.event_id
LEFT JOIN event.delivery_attempt a ON a.delivery_id=d.id
LEFT JOIN event.delivery_acknowledgement x ON x.attempt_id=a.id
LEFT JOIN event.delivery_checkpoint p ON p.subscription_id=d.subscription_id
WHERE d.tenant_id=:'tenant_id'::bigint AND d.warehouse_id=:'warehouse_id'::bigint
ORDER BY d.id DESC,a.id DESC LIMIT 100;

COMMIT;
