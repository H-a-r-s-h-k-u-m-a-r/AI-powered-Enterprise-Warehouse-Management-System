-- Run with psql -X -v ON_ERROR_STOP=1 -v tenant_id=<id> -v warehouse_id=<id> -f docs/inventory-diagnostics.sql
-- Use a trusted support reader. Interactive users should use the authorization-aware diagnostics API.
BEGIN READ ONLY;
SET LOCAL statement_timeout = '5s';

-- Physical consistency, ledger sums and active commitments.
SELECT kind,entity_id,reference,observed_at,correlation_id,reason_code_id,detail
FROM inventory.diagnostic_finding
WHERE tenant_id=:'tenant_id'::bigint AND warehouse_id=:'warehouse_id'::bigint
    AND kind IN ('BALANCE_INCONSISTENCY','LEDGER_BALANCE_MISMATCH','ORPHANED_RESERVATION','STALE_RESERVATION')
ORDER BY observed_at DESC, id DESC
LIMIT 100;

-- Condition or review findings. Respect count-approval and reconciliation authorization at presentation.
SELECT kind,entity_type,entity_id,reference,observed_at,correlation_id,reason_code_id,detail
FROM inventory.diagnostic_finding
WHERE tenant_id=:'tenant_id'::bigint AND warehouse_id=:'warehouse_id'::bigint
    AND kind IN ('ACTIVE_HOLD','EXPIRED_INVENTORY','UNRESOLVED_VARIANCE','RECONCILIATION_DIFFERENCE')
ORDER BY observed_at DESC, id DESC
LIMIT 100;

-- Expected transaction confirmation with the business operation and correlation ID.
SELECT entity_type,entity_id,reference,observed_at,correlation_id,reason_code_id,detail AS expected_event
FROM inventory.diagnostic_finding
WHERE tenant_id=:'tenant_id'::bigint AND warehouse_id=:'warehouse_id'::bigint
    AND kind='MISSING_CONFIRMATION_EVENT'
ORDER BY observed_at DESC, id DESC
LIMIT 100;

COMMIT;
