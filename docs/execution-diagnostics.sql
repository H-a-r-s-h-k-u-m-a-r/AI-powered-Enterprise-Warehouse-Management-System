-- psql -v tenant_id=<id> -v warehouse_id=<id> -f docs/execution-diagnostics.sql
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SET LOCAL statement_timeout = '5s';

SELECT wave_id,code,entity_type,reference_id,detail,observed_at,correlation_id
FROM task.execution_finding
WHERE tenant_id=:'tenant_id'::bigint AND warehouse_id=:'warehouse_id'::bigint
  AND code IN ('MISSING_PICK_TASK','STUCK_TASK_DEPENDENCY','UNFULFILLED_REPLENISHMENT',
               'INVALID_RESERVATION','SHORT_PICK_DISCREPANCY','PICK_ALLOCATION_MISMATCH')
ORDER BY observed_at DESC,id DESC
LIMIT 100;

SELECT wave_id,code,entity_type,reference_id,detail,observed_at,correlation_id
FROM task.execution_finding
WHERE tenant_id=:'tenant_id'::bigint AND warehouse_id=:'warehouse_id'::bigint
  AND code IN ('PACK_PICK_MISMATCH','INVALID_CARTON_CONTENT','CARTON_CLOSURE_FAILURE',
               'MISSING_LABEL','MISSING_STAGING_CONFIRMATION','INCONSISTENT_WAVE_COUNTERS','MISSING_EXECUTION_EVENT')
ORDER BY observed_at DESC,id DESC
LIMIT 100;

COMMIT;
