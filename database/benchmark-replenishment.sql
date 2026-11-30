\set ON_ERROR_STOP on
BEGIN;
DO $guard$
BEGIN
    IF current_database() <> 'warehouse_os_test' THEN
        RAISE EXCEPTION 'The plan comparison requires warehouse_os_test';
    END IF;
END
$guard$;

WITH test_tenant AS (
    INSERT INTO tenant.tenant_master(code,name) VALUES ('PH19_PLAN','Synthetic plan tenant') RETURNING id
), test_company AS (
    INSERT INTO tenant.company_master(tenant_id,code,name)
    SELECT id,'PLAN','Synthetic company' FROM test_tenant RETURNING id,tenant_id
), test_warehouse AS (
    INSERT INTO facility.warehouse_master(company_id,code,name)
    SELECT id,'PLAN','Synthetic warehouse' FROM test_company RETURNING id,company_id
), test_scope AS (
    INSERT INTO workbench.warehouse_scope(tenant_id,warehouse_id,company_id)
    SELECT c.tenant_id,w.id,c.id FROM test_warehouse w JOIN test_company c ON c.id=w.company_id
    RETURNING tenant_id,warehouse_id
)
INSERT INTO workbench.scope_lease(token,backend_pid,tenant_id,warehouse_id)
SELECT gen_random_uuid(),pg_backend_pid(),tenant_id,warehouse_id FROM test_scope RETURNING token
\gset

SELECT set_config('warehouse_diagnostics.lease', :'token', true) IS NOT NULL AS lease_bound;
SET SESSION AUTHORIZATION warehouse_diagnostics;
SET LOCAL statement_timeout='2500ms';
SET LOCAL lock_timeout='200ms';
SELECT count(*) = 1 AS warehouse_bound FROM diagnostics.active_scope()
\gset
\if :warehouse_bound
    \echo Warehouse scope verified.
\else
    DO $$ BEGIN RAISE EXCEPTION 'Expected one leased warehouse'; END $$;
\endif

-- Keep a legacy timeout in the output and continue to the dedicated view.
SAVEPOINT legacy;
\echo Legacy projection
\set ON_ERROR_STOP off
EXPLAIN (ANALYZE, BUFFERS)
SELECT wave_id,code,entity_type,reference_id,observed_at,correlation_id
FROM diagnostics.execution_findings WHERE code='UNFULFILLED_REPLENISHMENT' LIMIT 25;
\set ON_ERROR_STOP on
ROLLBACK TO SAVEPOINT legacy;

\echo Dedicated projection
EXPLAIN (ANALYZE, BUFFERS)
SELECT wave_id,code,entity_type,reference_id,observed_at,correlation_id
FROM diagnostics.replenishment_dependency WHERE code='UNFULFILLED_REPLENISHMENT' LIMIT 25;

SELECT to_regclass('diagnostics.missing_pick_task') IS NOT NULL AS has_pick_projection
\gset
\if :has_pick_projection
SAVEPOINT legacy_pick;
\echo Legacy missing pick projection
\set ON_ERROR_STOP off
EXPLAIN (ANALYZE, BUFFERS)
SELECT wave_id,code,entity_type,reference_id,observed_at,correlation_id
FROM diagnostics.execution_findings WHERE code='MISSING_PICK_TASK' LIMIT 25;
\set ON_ERROR_STOP on
ROLLBACK TO SAVEPOINT legacy_pick;

\echo Dedicated missing pick projection
EXPLAIN (ANALYZE, BUFFERS)
SELECT wave_id,code,entity_type,reference_id,observed_at,correlation_id
FROM diagnostics.missing_pick_task WHERE code='MISSING_PICK_TASK' LIMIT 25;
\endif
ROLLBACK;
