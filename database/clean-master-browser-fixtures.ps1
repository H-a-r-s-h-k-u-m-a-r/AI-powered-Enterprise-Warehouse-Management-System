# Removes only Phase 5 browser fixtures from the dedicated local test database.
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
CREATE TEMP TABLE master_browser_tenant ON COMMIT DROP AS
SELECT id FROM tenant.tenant_master WHERE code ~ '^MD_E2E_[A-F0-9]{8}$';
DELETE FROM master.item_storage_rule WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM master.item_warehouse WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM master.item_barcode WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM master.item_dimension WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM master.item_packaging WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM master.item_uom WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM master.item_master WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM master.item_category WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM master.reason_code WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM master.route_master WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM master.store_master WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM master.customer_master WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM master.supplier_master WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM master.carrier_master WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM master.address_master WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM facility.location_master WHERE warehouse_id IN (
    SELECT warehouse.id FROM facility.warehouse_master warehouse
    JOIN tenant.company_master company ON company.id = warehouse.company_id
    WHERE company.tenant_id IN (SELECT id FROM master_browser_tenant)
);
DELETE FROM facility.warehouse_zone WHERE warehouse_id IN (
    SELECT warehouse.id FROM facility.warehouse_master warehouse
    JOIN tenant.company_master company ON company.id = warehouse.company_id
    WHERE company.tenant_id IN (SELECT id FROM master_browser_tenant)
);
DELETE FROM facility.warehouse_master WHERE company_id IN (
    SELECT id FROM tenant.company_master WHERE tenant_id IN (SELECT id FROM master_browser_tenant)
);
DELETE FROM tenant.company_master WHERE tenant_id IN (SELECT id FROM master_browser_tenant);
DELETE FROM tenant.tenant_master WHERE id IN (SELECT id FROM master_browser_tenant);
COMMIT;
'@ | & (Join-Path $PostgresBin 'psql.exe') -X -w -q -h 127.0.0.1 -p $port -U warehouse_app -d warehouse_os_test -v ON_ERROR_STOP=1
    if ($LASTEXITCODE -ne 0) { throw 'Master data browser fixture cleanup failed.' }
    Write-Output 'Master data browser fixtures removed from warehouse_os_test.'
} finally {
    $env:PGPASSWORD = $previous
}
