# Report a logical backup and restore drill using a disconnected test template.
param(
    [string]$PostgresBin = (Join-Path $env:ProgramFiles 'PostgreSQL\18\bin'),
    [switch]$CheckIndex
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
if ($env:WAREHOUSE_DB_URL -notmatch '^jdbc:postgresql://127\.0\.0\.1:(?<port>\d+)/warehouse_os_test$' -or
    $env:WAREHOUSE_MIGRATION_USER -ne 'warehouse_app' -or -not $env:WAREHOUSE_MIGRATION_PASSWORD -or
    -not $env:WAREHOUSE_UPGRADE_ADMIN_PASSWORD) {
    throw 'Load the isolated test database credentials and administrator credential before running the drill.'
}
$port = ([uri]$env:WAREHOUSE_DB_URL.Substring(5)).Port
$suffix = [guid]::NewGuid().ToString('N').Substring(0,12)
$source = "warehouse_os_backup_source_$suffix"
$target = "warehouse_os_backup_restore_$suffix"
$root = Split-Path -Parent $PSScriptRoot
$folder = Join-Path $root ".local\backup-drill-$suffix"
$archive = Join-Path $folder 'warehouse.dump'

$connection = @('-w', '-h', '127.0.0.1', '-p', "$port")
$previous = [Environment]::GetEnvironmentVariable('PGPASSWORD')

function Invoke-Sql([string]$login, [string]$database, [string]$statement) {
    $env:PGPASSWORD = if ($login -eq 'warehouse_local_admin') { $env:WAREHOUSE_UPGRADE_ADMIN_PASSWORD } else { $env:WAREHOUSE_MIGRATION_PASSWORD }
    $response = & (Join-Path $PostgresBin 'psql.exe') -X -qAt @connection -U $login -d $database -v ON_ERROR_STOP=1 -c $statement
    if ($LASTEXITCODE -ne 0) { throw "PostgreSQL command failed on $database." }
    return $response
}

$created = [Collections.Generic.List[string]]::new()
$folderCreated = $false
try {
    $null = New-Item -ItemType Directory -Path $folder
    $folderCreated = $true
    $sid = [System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    & icacls.exe $folder /inheritance:r /grant:r "*${sid}:(OI)(CI)F" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not restrict the drill backup directory.' }
    $null = Invoke-Sql 'warehouse_local_admin' 'postgres' "CREATE DATABASE $source OWNER warehouse_app TEMPLATE warehouse_os_test"
    $created.Add($source)
    $null = Invoke-Sql 'warehouse_local_admin' 'postgres' "REVOKE CONNECT ON DATABASE $source FROM PUBLIC"
    $null = Invoke-Sql 'warehouse_local_admin' 'postgres' "CREATE DATABASE $target OWNER warehouse_app TEMPLATE template0"
    $created.Add($target)
    $null = Invoke-Sql 'warehouse_local_admin' 'postgres' "REVOKE CONNECT ON DATABASE $target FROM PUBLIC"
    $fixture = @'
WITH t AS (
    INSERT INTO tenant.tenant_master(code,name) VALUES ('BACKUP_DRILL','Synthetic backup tenant') RETURNING id
), c AS (
    INSERT INTO tenant.company_master(tenant_id,code,name) SELECT id,'BACKUP_DRILL','Synthetic company' FROM t RETURNING id,tenant_id
), w AS (
    INSERT INTO facility.warehouse_master(company_id,code,name) SELECT id,'BACKUP_DRILL','Synthetic warehouse' FROM c RETURNING id,company_id
), z AS (
    INSERT INTO facility.warehouse_zone(warehouse_id,code,name) SELECT id,'BACKUP_DRILL','Synthetic zone' FROM w RETURNING id,warehouse_id
), l AS (
    INSERT INTO facility.location_master(warehouse_id,zone_id,code,name)
    SELECT warehouse_id,id,'BACKUP_DRILL','Synthetic location' FROM z RETURNING id
), operating AS (
    INSERT INTO config.operating_warehouse(tenant_id,company_id,warehouse_id)
    SELECT c.tenant_id,c.id,w.id FROM w JOIN c ON c.id=w.company_id RETURNING tenant_id,warehouse_id
), job AS (
    INSERT INTO scheduler.job_definition(tenant_id,warehouse_id,code,handler,enabled,timeout_seconds,grace_seconds)
    SELECT tenant_id,warehouse_id,'BACKUP_DRILL','HEALTH_CHECK',false,15,60 FROM operating
    RETURNING id,tenant_id,warehouse_id
)
INSERT INTO scheduler.job_execution(tenant_id,warehouse_id,job_id,correlation_id,scheduled_at,available_at,
    grace_at,completed_at,status,handler,parameters,priority,timeout_seconds,max_attempts,result_code)
SELECT tenant_id,warehouse_id,id,gen_random_uuid(),statement_timestamp(),statement_timestamp(),
    statement_timestamp()+interval '1 minute',statement_timestamp(),'SUCCEEDED','HEALTH_CHECK','{}',100,15,1,'DRILL_RESULT'
FROM job;
'@
    $null = Invoke-Sql 'warehouse_app' $source $fixture
    $check = @'
SELECT t.code,c.code,w.code,z.code,l.code,o.warehouse_id=w.id,j.code,e.status,e.result_code,e.correlation_id
FROM config.operating_warehouse o JOIN tenant.tenant_master t ON t.id=o.tenant_id
JOIN tenant.company_master c ON c.id=o.company_id AND c.tenant_id=t.id
JOIN facility.warehouse_master w ON w.id=o.warehouse_id AND w.company_id=c.id
JOIN facility.warehouse_zone z ON z.warehouse_id=w.id
JOIN facility.location_master l ON l.warehouse_id=w.id AND l.zone_id=z.id
JOIN scheduler.job_definition j ON j.tenant_id=o.tenant_id AND j.warehouse_id=o.warehouse_id
JOIN scheduler.job_execution e ON e.tenant_id=j.tenant_id AND e.warehouse_id=j.warehouse_id AND e.job_id=j.id
WHERE t.code='BACKUP_DRILL';
'@
    $expected = Invoke-Sql 'warehouse_app' $source $check
    if ($expected -isnot [string] -or $expected -notmatch '^(BACKUP_DRILL\|){5}t\|BACKUP_DRILL\|SUCCEEDED\|DRILL_RESULT\|[0-9a-f-]{36}$') {
        throw 'The fixture relationships were not verified in the source database.'
    }
    $versionSql = @'
SELECT coalesce(jsonb_agg(jsonb_build_array(installed_rank,version,description,type,script,checksum)
                         ORDER BY installed_rank)::text,'[]')
FROM warehouseos_meta.flyway_schema_history WHERE success;
'@
    $sourceHistory = Invoke-Sql 'warehouse_app' $source $versionSql
    $clock = [Diagnostics.Stopwatch]::StartNew()
    $env:PGPASSWORD = $env:WAREHOUSE_MIGRATION_PASSWORD
    & (Join-Path $PostgresBin 'pg_dump.exe') @connection -U warehouse_app -d $source --format=custom --file=$archive
    if ($LASTEXITCODE -ne 0) { throw 'The logical backup failed.' }
    $backupMs = $clock.ElapsedMilliseconds
    $sha = (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash
    $clock.Restart()
    & (Join-Path $PostgresBin 'pg_restore.exe') @connection -U warehouse_app -d $target --single-transaction --exit-on-error --no-owner $archive
    if ($LASTEXITCODE -ne 0) { throw 'The isolated restore failed.' }
    $restoreMs = $clock.ElapsedMilliseconds
    if ((Invoke-Sql 'warehouse_app' $target $check) -ne $expected -or
        (Invoke-Sql 'warehouse_app' $target $versionSql) -ne $sourceHistory) {
        throw 'The restored business relationships or Flyway history differ.'
    }
    $indexVerified = $null
    if ($CheckIndex) {
        $null = Invoke-Sql 'warehouse_local_admin' $target @'
SET statement_timeout='5s';
SET lock_timeout='200ms';
CREATE SCHEMA backup_integrity;
CREATE EXTENSION amcheck WITH SCHEMA backup_integrity;
SELECT backup_integrity.bt_index_check('facility.location_zone_catalog_idx'::regclass, true);
'@
        $indexVerified = $true
    }
    [pscustomobject]@{BackupMilliseconds=$backupMs;RestoreMilliseconds=$restoreMs;
        ArchiveBytes=(Get-Item -LiteralPath $archive).Length;Sha256=$sha;CatalogAndScopeVerified=$true;
        RestoredBtreeVerified=$indexVerified}
} finally {
    $remaining = [Collections.Generic.List[string]]::new()
    try {
        foreach ($database in $created) {
            if ($database -notmatch '^warehouse_os_backup_(source|restore)_[0-9a-f]{12}$') { throw 'Unexpected disposable database name.' }
            try { $null = Invoke-Sql 'warehouse_local_admin' 'postgres' "DROP DATABASE $database" }
            catch { $remaining.Add($database) }
        }
    } finally {
        [Environment]::SetEnvironmentVariable('PGPASSWORD',$previous)
        if ($folderCreated) {
            if (Test-Path -LiteralPath $archive) { Remove-Item -LiteralPath $archive }
            Remove-Item -LiteralPath $folder
        }
    }
    if ($remaining.Count -gt 0) { throw "Could not drop disposable databases $($remaining -join ', ')." }
}
