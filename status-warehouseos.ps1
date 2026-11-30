[CmdletBinding()]
param([ValidatePattern('^[a-zA-Z0-9-]{1,32}$')][string]$Instance = 'development')

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'scripts/warehouseos-local.ps1')
$state = Get-WarehouseStatePath $Instance
$records = @(Read-WarehouseState $state)
if (!$records) { Write-Output "No launcher records for '$Instance'."; return }

foreach ($entry in $records) {
    $origin = "http://127.0.0.1:$($entry.Port)"
    $tracked = Get-WarehouseTrackedProcess $entry
    $listener = Get-WarehouseOwner $entry.Port
    $ready = if (!$tracked -or !$listener) { 'STOPPED' }
        elseif ($entry.Name -eq 'PostgreSQL') { 'LISTENING' }
        elseif (Test-WarehouseReady $entry.Name $origin $entry.Realm) { 'READY' }
        else { 'STARTING_OR_UNHEALTHY' }
    [pscustomobject]@{Service=$entry.Name;State=$ready;Managed=$entry.Managed;LauncherPid=$entry.ProcessId;
        ListenerPid=$listener.Id;Url=if ($entry.Name -eq 'PostgreSQL') { "postgresql://127.0.0.1:$($entry.Port)" } else { $origin };
        Logs=$entry.Logs}
}
