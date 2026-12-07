[CmdletBinding()]
param([ValidateRange(0, 600)][int]$WaitSeconds = 60)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'public-demo-common.ps1')
$launch = Read-PublicDemoLaunch
$process = Get-PublicDemoProcess $launch
if (!$process) {
    'Public demo supervisor is stopped.'
    return
}

$until = [DateTime]::UtcNow.AddSeconds(15)
do {
    $run = Get-PublicDemoRun $launch
    if ($run -or $process.HasExited) { break }
    Start-Sleep -Milliseconds 400
} while ([DateTime]::UtcNow -lt $until)
if ($process.HasExited) {
    'Public demo supervisor is stopped.'
    return
}
if (!$run) { throw "The supervisor has yet to create its run directory. See $($launch.stderr)." }
New-Item -ItemType File -Path (Join-Path $run 'stop') -Force | Out-Null
if ($WaitSeconds -and $process.WaitForExit($WaitSeconds * 1000)) {
    $provider = if ($launch.provider) { $launch.provider } else { 'cloudflare' }
    "Public demo supervisor and its owned $provider tunnel stopped."
} else {
    'Public demo shutdown requested. The current provisioning step may still be finishing.'
}
