-- Supply tenant_id and warehouse_id as psql variables. Use a trusted, read-only support account.
BEGIN READ ONLY;
SET LOCAL statement_timeout = '5s';

-- Explain demand missing from the eligible planner and current operational blockers.
SELECT diagnostic_code,order_id,line_id,order_code,business_reference,policy_revision,observed_at,correlation_id,reason_code_id,detail
FROM outbound.diagnostic_finding
WHERE tenant_id=:'tenant_id'::bigint AND warehouse_id=:'warehouse_id'::bigint
  AND diagnostic_code IN ('ORDER_MISSING_FROM_PLANNER','INVALID_ITEM_CONFIGURATION','INVALID_UOM_CONVERSION','MISSING_ROUTE',
      'ACTIVE_ORDER_HOLD','OUTSIDE_PLANNING_WINDOW','AGED_OPEN_ORDER')
ORDER BY observed_at DESC,id DESC LIMIT 100;

-- Import error and duplicate evidence. Restrict access to authorized import operators.
SELECT diagnostic_code,order_id,business_reference,policy_revision,observed_at,correlation_id,detail
FROM outbound.diagnostic_finding
WHERE tenant_id=:'tenant_id'::bigint AND warehouse_id=:'warehouse_id'::bigint
  AND diagnostic_code IN ('FAILED_IMPORT','DUPLICATE_EXTERNAL_ORDER')
ORDER BY observed_at DESC,id DESC LIMIT 100;

-- Reconcile execution counters and correlated confirmation records.
SELECT diagnostic_code,order_id,line_id,business_reference,policy_revision,observed_at,correlation_id,reason_code_id,detail
FROM outbound.diagnostic_finding
WHERE tenant_id=:'tenant_id'::bigint AND warehouse_id=:'warehouse_id'::bigint
  AND diagnostic_code IN ('INCONSISTENT_FULFILLMENT','MISSING_OUTBOX_EVENT')
ORDER BY observed_at DESC,id DESC LIMIT 100;

COMMIT;
