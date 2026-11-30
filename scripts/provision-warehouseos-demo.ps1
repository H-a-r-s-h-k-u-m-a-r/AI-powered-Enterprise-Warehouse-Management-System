[CmdletBinding(SupportsShouldProcess)]
param(
    [Parameter(Mandatory)][ValidateSet('Create','Remove')][string]$Action,
    [ValidatePattern('^DEMO_[A-F0-9]{8}$')][string]$TenantCode
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if ($Action -eq 'Remove') {
    if (!$TenantCode) { throw 'Supply the exact demo tenant code printed at creation.' }
    if ($PSCmdlet.ShouldProcess("isolated warehouse_os_test tenant $TenantCode", 'Remove synthetic demo records')) {
        & (Join-Path $root 'database/local-postgres.ps1') -Action Start -TestDatabase
        & (Join-Path $root 'database/clean-inbound-browser-fixtures.ps1') -DemoTenantCode $TenantCode
    }
    return
}

if (!$env:WAREHOUSE_E2E_URL -or $env:WAREHOUSE_E2E_URL -notmatch '^http://127\.0\.0\.1:[0-9]+/?$') {
    throw 'Set WAREHOUSE_E2E_URL to the isolated loopback frontend.'
}
foreach ($flag in @('OPERATIONS','AUTOMATION','SUPPORT','RECOVERY','PREDICTION')) {
    if ([Environment]::GetEnvironmentVariable("WAREHOUSE_E2E_$flag") -ne 'true') {
        throw "Prepare the isolated $flag verification services and environment first."
    }
}
if (!$TenantCode) { $TenantCode = 'DEMO_' + [guid]::NewGuid().ToString('N').Substring(0,8).ToUpperInvariant() }
if (!$PSCmdlet.ShouldProcess("isolated warehouse_os_test tenant $TenantCode", 'Create synthetic demo through signed business workflows')) { return }

$previous = $env:WAREHOUSE_DEMO_TENANT_CODE
Write-Output "Demo tenant code $TenantCode. Keep this code for scope-specific cleanup."
$env:WAREHOUSE_DEMO_TENANT_CODE = $TenantCode
Push-Location (Join-Path $root 'frontend')
try {
    npm.cmd run test:e2e -- --grep 'receives, allocates, picks'
    if ($LASTEXITCODE -ne 0) { throw "Demo scenario stopped before completion. Review the output and clean up only $TenantCode." }
} finally {
    Pop-Location
    [Environment]::SetEnvironmentVariable('WAREHOUSE_DEMO_TENANT_CODE',$previous)
}
