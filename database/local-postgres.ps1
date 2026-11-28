param(
    [ValidateSet('Start', 'Stop', 'Status')]
    [string]$Action = 'Start',
    [string]$PostgresBin = (Join-Path $env:ProgramFiles 'PostgreSQL\18\bin'),
    [switch]$TestDatabase
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$projectRoot = Split-Path -Parent $PSScriptRoot
$stateDir = Join-Path $projectRoot '.local\postgres-dev'
$dataDir = Join-Path $stateDir 'data'
$versionFile = Join-Path $dataDir 'PG_VERSION'
$databaseName = if ($TestDatabase) { 'warehouse_os_test' } else { 'warehouse_os' }
$readyFile = Join-Path $stateDir $(if ($TestDatabase) { 'provisioned-test-runtime' } else { 'provisioned-runtime' })
$pgCtl = Join-Path $PostgresBin 'pg_ctl.exe'
$port = 55432

function Get-LocalPassword([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) {
        $bytes = [byte[]]::new(32)
        $random = [Security.Cryptography.RandomNumberGenerator]::Create()
        try {
            $random.GetBytes($bytes)
        } finally {
            $random.Dispose()
        }
        $password = [BitConverter]::ToString($bytes).Replace('-', '')
        $encrypted = ConvertTo-SecureString -String $password -AsPlainText -Force | ConvertFrom-SecureString
        Set-Content -LiteralPath $Path -Value $encrypted -Encoding Ascii
    }

    $encrypted = (Get-Content -LiteralPath $Path -Raw).Trim()
    $password = ConvertTo-SecureString -String $encrypted
    return [Net.NetworkCredential]::new('', $password).Password
}

if (-not (Test-Path -LiteralPath $pgCtl)) {
    throw "pg_ctl.exe was not found in '$PostgresBin'. Pass -PostgresBin with the installed PostgreSQL bin directory."
}

$initialized = Test-Path -LiteralPath $versionFile
$running = $false
if ($initialized) {
    $status = & $pgCtl status -D $dataDir
    $statusCode = $LASTEXITCODE
    if ($statusCode -notin @(0, 3)) { throw "pg_ctl status failed with exit code $statusCode." }
    $running = $statusCode -eq 0
}

if ($Action -eq 'Status') {
    if ($initialized) { Write-Output $status } else { Write-Output 'WarehouseOS PostgreSQL is uninitialized.' }
    return
}

if ($Action -eq 'Stop') {
    if ($running) {
        & $pgCtl stop -D $dataDir -m fast -w -t 30
        if ($LASTEXITCODE -ne 0) { throw 'WarehouseOS PostgreSQL did not stop.' }
    } else {
        Write-Output 'WarehouseOS PostgreSQL is stopped.'
    }
    return
}

$null = New-Item -ItemType Directory -Path $stateDir -Force
$appPasswordFile = Join-Path $stateDir 'app-password'
$runtimePasswordFile = Join-Path $stateDir 'runtime-password'
$diagnosticPasswordFile = Join-Path $stateDir 'diagnostic-password'
$diagnosticReadyFile = Join-Path $stateDir 'provisioned-diagnostic-login'
$adminPasswordFile = Join-Path $stateDir 'admin-password'
if ($initialized -and (-not (Test-Path -LiteralPath $appPasswordFile) -or -not (Test-Path -LiteralPath $adminPasswordFile))) {
    throw "The existing WarehouseOS cluster is missing its encrypted credentials in '$stateDir'."
}
$appPassword = Get-LocalPassword $appPasswordFile
$runtimePassword = Get-LocalPassword $runtimePasswordFile
$diagnosticPassword = Get-LocalPassword $diagnosticPasswordFile

if (-not $initialized) {
    $adminPassword = Get-LocalPassword $adminPasswordFile
    $initPasswordFile = (New-TemporaryFile).FullName
    try {
        Set-Content -LiteralPath $initPasswordFile -Value $adminPassword -Encoding Ascii
        & (Join-Path $PostgresBin 'initdb.exe') -D $dataDir -U warehouse_local_admin -A scram-sha-256 --encoding=UTF8 --locale=C "--pwfile=$initPasswordFile"
        if ($LASTEXITCODE -ne 0) { throw 'WarehouseOS PostgreSQL initialization failed.' }
    } finally {
        Remove-Item -LiteralPath $initPasswordFile
    }
}

if (-not $running) {
    $logFile = Join-Path $stateDir 'postgres.log'
    & $pgCtl start -D $dataDir -l $logFile -w -t 30 -o "-h 127.0.0.1 -p $port -c shared_buffers=64MB -c max_connections=20"
    if ($LASTEXITCODE -ne 0) { throw "WarehouseOS PostgreSQL could not start. See '$logFile'." }
}

$psql = Join-Path $PostgresBin 'psql.exe'
$previousPgPassword = $env:PGPASSWORD
$previousSetupPassword = $env:WAREHOUSE_SETUP_APP_PASSWORD
$previousRuntimePassword = $env:WAREHOUSE_SETUP_RUNTIME_PASSWORD
$previousDiagnosticPassword = $env:WAREHOUSE_SETUP_DIAGNOSTIC_PASSWORD
try {
    if (-not (Test-Path -LiteralPath $readyFile)) {
        $env:PGPASSWORD = Get-LocalPassword $adminPasswordFile
        $env:WAREHOUSE_SETUP_APP_PASSWORD = $appPassword
        $env:WAREHOUSE_SETUP_RUNTIME_PASSWORD = $runtimePassword
        @'
\getenv app_password WAREHOUSE_SETUP_APP_PASSWORD
\getenv runtime_password WAREHOUSE_SETUP_RUNTIME_PASSWORD
SELECT 'CREATE ROLE warehouse_app LOGIN'
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'warehouse_app') \gexec
ALTER ROLE warehouse_app LOGIN PASSWORD :'app_password';
SELECT 'CREATE ROLE warehouse_runtime LOGIN'
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'warehouse_runtime') \gexec
ALTER ROLE warehouse_runtime LOGIN PASSWORD :'runtime_password';
SELECT format('CREATE DATABASE %I OWNER warehouse_app', :'database_name')
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = :'database_name') \gexec
SELECT format('REVOKE CONNECT ON DATABASE %I FROM PUBLIC', :'database_name') \gexec
SELECT format('GRANT CONNECT ON DATABASE %I TO warehouse_runtime', :'database_name') \gexec
'@ | & $psql -X -w -h 127.0.0.1 -p $port -U warehouse_local_admin -d postgres -v ON_ERROR_STOP=1 -v "database_name=$databaseName"
        if ($LASTEXITCODE -ne 0) { throw 'WarehouseOS database provisioning failed.' }
        $null = New-Item -ItemType File -Path $readyFile
    }
    if (-not (Test-Path -LiteralPath $diagnosticReadyFile)) {
        $env:PGPASSWORD = Get-LocalPassword $adminPasswordFile
        $env:WAREHOUSE_SETUP_DIAGNOSTIC_PASSWORD = $diagnosticPassword
        @'
\getenv diagnostic_password WAREHOUSE_SETUP_DIAGNOSTIC_PASSWORD
SELECT 'CREATE ROLE warehouse_diagnostics LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS'
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'warehouse_diagnostics') \gexec
ALTER ROLE warehouse_diagnostics PASSWORD :'diagnostic_password';
ALTER ROLE warehouse_diagnostics SET default_transaction_read_only TO on;
ALTER ROLE warehouse_diagnostics SET search_path TO pg_catalog;
ALTER ROLE warehouse_diagnostics SET statement_timeout TO '2500ms';
ALTER ROLE warehouse_diagnostics SET lock_timeout TO '200ms';
ALTER ROLE warehouse_diagnostics SET idle_in_transaction_session_timeout TO '15s';
'@ | & $psql -X -w -h 127.0.0.1 -p $port -U warehouse_local_admin -d postgres -v ON_ERROR_STOP=1
        if ($LASTEXITCODE -ne 0) { throw 'WarehouseOS diagnostic login provisioning failed.' }
        $null = New-Item -ItemType File -Path $diagnosticReadyFile
    }
    $env:PGPASSWORD = $runtimePassword
    & $psql -X -w -h 127.0.0.1 -p $port -U warehouse_runtime -d $databaseName -v ON_ERROR_STOP=1 -c 'SELECT 1' | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'The WarehouseOS runtime role could not connect.' }
} finally {
    $env:PGPASSWORD = $previousPgPassword
    $env:WAREHOUSE_SETUP_APP_PASSWORD = $previousSetupPassword
    $env:WAREHOUSE_SETUP_RUNTIME_PASSWORD = $previousRuntimePassword
    $env:WAREHOUSE_SETUP_DIAGNOSTIC_PASSWORD = $previousDiagnosticPassword
}

$env:WAREHOUSE_DB_URL = "jdbc:postgresql://127.0.0.1:$port/$databaseName"
$env:WAREHOUSE_DB_USER = 'warehouse_runtime'
$env:WAREHOUSE_DB_PASSWORD = $runtimePassword
$env:WAREHOUSE_DIAGNOSTICS_PASSWORD = $diagnosticPassword
$env:WAREHOUSE_MIGRATION_USER = 'warehouse_app'
$env:WAREHOUSE_MIGRATION_PASSWORD = $appPassword
Write-Output "WarehouseOS database '$databaseName' is ready on port $port. Start the backend in this terminal."
