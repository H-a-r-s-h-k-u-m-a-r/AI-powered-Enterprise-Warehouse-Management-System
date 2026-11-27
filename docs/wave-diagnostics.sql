-- Run with psql -v tenant_id=<id> -v warehouse_id=<id>.
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SET LOCAL statement_timeout = '5s';

-- Why a wave cannot currently produce a releasable plan.
SELECT wave_code, wave_id, plan_id, reference_id, diagnostic_code, detail,
       observed_at, policy_revision, outbound_policy_revision, correlation_id
FROM wave.diagnostic_finding
WHERE tenant_id = :'tenant_id'::bigint AND warehouse_id = :'warehouse_id'::bigint
  AND diagnostic_code IN ('WAVE_PLANNING_FAILURE','STALE_WAVE_PLAN','MISSING_WAVE_MEMBERSHIP',
                          'INVENTORY_UNAVAILABLE','ALLOCATION_SHORTAGE','INVALID_INVENTORY_CANDIDATE',
                          'REPLENISHMENT_REQUIRED')
ORDER BY observed_at DESC, id DESC
LIMIT 100;

-- Which committed records lack corresponding execution or confirmation evidence.
SELECT wave_code, wave_id, plan_id, reference_id, diagnostic_code, detail,
       observed_at, policy_revision, outbound_policy_revision, correlation_id
FROM wave.diagnostic_finding
WHERE tenant_id = :'tenant_id'::bigint AND warehouse_id = :'warehouse_id'::bigint
  AND diagnostic_code IN ('MISSING_RESERVATION','ORPHANED_RESERVATION','DUPLICATE_EXECUTION_COMMITMENT',
                          'MISSING_PICK_TASK','MISSING_RELEASE_EVENT','INCONSISTENT_FULFILLMENT')
ORDER BY observed_at DESC, id DESC
LIMIT 100;

COMMIT;
