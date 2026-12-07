[CmdletBinding()]
param([switch]$Disable)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'public-demo-common.ps1')
$launcher = Join-Path $PSScriptRoot 'start-public-demo.ps1'
$arguments = "-NoLogo -NoProfile -NonInteractive -WindowStyle Hidden -File `"$launcher`" -Provider ngrok -Monitor"
$existing = Get-ScheduledTask -TaskName $PublicDemoTaskName -TaskPath '\' -ErrorAction SilentlyContinue
if ($existing -and ($existing.Actions.Count -ne 1 -or $existing.Actions[0].Arguments -ne $arguments)) {
    throw 'The scheduled task belongs to another launcher. Use its original checkout to manage it.'
}
if ($Disable) {
    if ($existing) { $existing | Disable-ScheduledTask | Out-Null }
    'Automatic public demo startup is disabled.'
    return
}

$account = [Security.Principal.WindowsIdentity]::GetCurrent().Name
$powershell = Join-Path $env:SystemRoot 'System32/WindowsPowerShell/v1.0/powershell.exe'
$action = New-ScheduledTaskAction -Execute $powershell -Argument $arguments -WorkingDirectory $PublicDemoRepo
$trigger = New-ScheduledTaskTrigger -AtLogOn -User $account
$principal = New-ScheduledTaskPrincipal -UserId $account -LogonType Interactive -RunLevel Limited
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew `
    -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero) `
    -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)
Register-ScheduledTask -TaskName $PublicDemoTaskName -TaskPath '\' -Action $action -Trigger $trigger `
    -Principal $principal -Settings $settings -Description 'Starts the isolated WarehouseOS ngrok demo after Windows sign-in.' `
    -Force | Out-Null
$task = Get-ScheduledTask -TaskPath '\' -TaskName $PublicDemoTaskName
if ($task.State -eq 'Disabled' -or $task.Actions[0].Arguments -ne $arguments) {
    throw 'The Windows sign-in startup task did not verify.'
}
'Automatic public demo startup is enabled after Windows sign-in for this account.'
