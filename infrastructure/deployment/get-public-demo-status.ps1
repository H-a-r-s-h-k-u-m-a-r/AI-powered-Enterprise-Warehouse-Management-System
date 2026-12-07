$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'public-demo-common.ps1')
$launch = Read-PublicDemoLaunch
$process = Get-PublicDemoProcess $launch
$run = Get-PublicDemoRun $launch
$publication = Read-PublicDemoPublication $run
$components = [ordered]@{
    'React and Caddy' = 18880
    'Spring Boot' = 18881
    'Keycloak' = 18882
    'Python AI engine' = 18883
    'Isolated PostgreSQL' = 18884
}
$listeners = @(Get-NetTCPConnection -State Listen -LocalAddress 127.0.0.1 -LocalPort @($components.Values) `
    -ErrorAction SilentlyContinue)
$status = [ordered]@{}
if (!$process) {
    $status.State = if ($run -and (Test-Path -LiteralPath (Join-Path $run 'stop'))) { 'Stopped' }
                    elseif ($launch) { 'Supervisor exited' } else { 'Stopped' }
} elseif ($run -and (Test-Path -LiteralPath (Join-Path $run 'stop'))) {
    $status.State = 'Stopping'
} elseif (!$publication) {
    $status.State = 'Starting'
} elseif ((Test-PublicDemoHttps $publication) -and (@($listeners.LocalPort | Sort-Object -Unique).Count -eq $components.Count)) {
    $status.State = 'Ready'
    $status.PublicUrl = $publication.url
    $status.SyntheticTenant = $publication.tenantCode
} else {
    $status.State = 'Degraded'
}
foreach ($component in $components.GetEnumerator()) {
    $status[$component.Key] = if ($component.Value -in $listeners.LocalPort) {
        "Listening on 127.0.0.1:$($component.Value)"
    } else { "No listener on $($component.Value)" }
}
$status.Tunnel = if ($status.State -eq 'Ready') { 'Public HTTPS and issuer passed' } else { 'Unverified' }
$status.Provider = if ($launch.provider) { $launch.provider } elseif ($launch) { 'cloudflare' }
if (Test-Path -LiteralPath $PublicDemoNgrokConfig) {
    $status.ConfiguredNgrokUrl = (Read-PublicDemoNgrok).origin
}
$startup = Get-ScheduledTask -TaskName $PublicDemoTaskName -TaskPath '\' -ErrorAction SilentlyContinue
$status.StartupTask = if ($startup) { $startup.State } else { 'Unregistered' }
$status.RunDirectory = $run
$status.LaunchLog = $launch.stdout
$status.ErrorLog = $launch.stderr
[pscustomobject]$status
