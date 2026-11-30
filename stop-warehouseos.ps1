[CmdletBinding()]
param(
    [ValidatePattern('^[a-zA-Z0-9-]{1,32}$')][string]$Instance = 'development',
    [string]$PostgresBin = (Join-Path $env:ProgramFiles 'PostgreSQL/18/bin')
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'scripts/warehouseos-local.ps1')
$state = Get-WarehouseStatePath $Instance
if (!(Test-Path -LiteralPath $state)) { Write-Output "No launcher records for '$Instance'."; return }
$lock = [IO.File]::Open((Join-Path $state 'operation.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
try {
    $records = @(Read-WarehouseState $state)
    foreach ($name in @('Frontend','Backend','AI','Keycloak','PostgreSQL')) {
        $entry = $records | Where-Object Name -eq $name | Select-Object -First 1
        if (!$entry -or !$entry.Managed) { continue }
        $process = Get-WarehouseTrackedProcess $entry
        if (!$process) {
            if (Get-WarehouseOwner $entry.Port) { throw "$name has a different listener. Preserved that process." }
            continue
        }
        if ($name -eq 'PostgreSQL') {
            $data = Join-Path $PSScriptRoot '.local/postgres-dev/data'
            $pidFile = Join-Path $data 'postmaster.pid'
            if ((Get-Content -LiteralPath $pidFile -TotalCount 1) -ne "$($process.Id)" -or $process.ProcessName -ne 'postgres') {
                throw 'The PostgreSQL cluster identity changed.'
            }
            & (Join-Path $PostgresBin 'pg_ctl.exe') stop -D $data -m smart -w -t 25
            if ($LASTEXITCODE -ne 0) { throw 'PostgreSQL is still waiting for its clients to disconnect.' }
        } else {
            & powershell.exe -NoLogo -NoProfile -File (Join-Path $PSScriptRoot 'scripts/stop-managed-console.ps1') `
                -ProcessId $process.Id -StartedTicks $entry.StartedTicks
            if ($LASTEXITCODE -ne 0) { throw "$name did not complete a verified graceful shutdown." }
        }
        if (Get-WarehouseOwner $entry.Port) { throw "$name still has a listener on port $($entry.Port)." }
        Write-Output "Stopped managed $name PID $($process.Id)."
    }
} finally { $lock.Dispose() }
