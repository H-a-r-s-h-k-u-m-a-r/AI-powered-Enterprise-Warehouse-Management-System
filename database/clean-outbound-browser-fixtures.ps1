# Removes dedicated outbound browser records from the isolated acceptance database.
param(
    [string]$PostgresBin = (Join-Path $env:ProgramFiles 'PostgreSQL\18\bin')
)

$ErrorActionPreference = 'Stop'
if ($env:WAREHOUSE_DB_URL -notmatch '^jdbc:postgresql://127\.0\.0\.1:(?<port>[0-9]+)/warehouse_os_test$') {
    throw 'Set the dedicated WarehouseOS test database using local-postgres.ps1 -TestDatabase.'
}
$port = $Matches.port
if ($env:WAREHOUSE_MIGRATION_USER -ne 'warehouse_app' -or -not $env:WAREHOUSE_MIGRATION_PASSWORD) {
    throw 'Load the local test database migration credentials.'
}
$previous = $env:PGPASSWORD
try {
    $env:PGPASSWORD = $env:WAREHOUSE_MIGRATION_PASSWORD
    @'
BEGIN;
DO $guard$
BEGIN
    IF current_database() <> 'warehouse_os_test' THEN
        RAISE EXCEPTION 'Browser fixture cleanup requires warehouse_os_test';
    END IF;
END
$guard$;
CREATE TEMP TABLE outbound_browser_tenant ON COMMIT DROP AS
SELECT id FROM tenant.tenant_master WHERE code ~ '^OUT_E2E_[A-F0-9]{8}$';
DELETE FROM event.operation_key WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM event.outbox_event WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.order_import_error WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.order_import_record WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.order_import_batch WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.order_eligibility_result WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.order_release_request WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.order_cancellation WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.order_backorder WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.order_split WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.order_exception WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.order_hold WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.order_status_history WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.order_route WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.order_address WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.order_fulfillment WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.outbound_order_line WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM outbound.outbound_order WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM config.outbound_policy WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM config.operating_warehouse WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM master.item_warehouse WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM master.item_master WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM master.route_master WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM master.store_master WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM master.customer_master WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM master.address_master WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM master.reason_code WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
CREATE TEMP TABLE outbound_browser_warehouse ON COMMIT DROP AS
SELECT w.id FROM facility.warehouse_master w JOIN tenant.company_master c ON c.id=w.company_id
WHERE c.tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM facility.warehouse_master WHERE id IN (SELECT id FROM outbound_browser_warehouse);
DELETE FROM tenant.company_master WHERE tenant_id IN (SELECT id FROM outbound_browser_tenant);
DELETE FROM tenant.tenant_master WHERE id IN (SELECT id FROM outbound_browser_tenant);
COMMIT;
'@ | & (Join-Path $PostgresBin 'psql.exe') -X -w -q -h 127.0.0.1 -p $port -U warehouse_app -d warehouse_os_test -v ON_ERROR_STOP=1
    if ($LASTEXITCODE -ne 0) { throw 'Outbound browser fixture cleanup failed.' }
    Write-Output 'Outbound browser fixtures removed from warehouse_os_test.'
} finally {
    $env:PGPASSWORD = $previous
}
