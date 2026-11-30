param([Parameter(Mandatory)][int]$ProcessId, [Parameter(Mandatory)][long]$StartedTicks)

$ErrorActionPreference = 'Stop'
$process = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
if (!$process) { return }
if ($process.StartTime.ToUniversalTime().Ticks -ne $StartedTicks) {
    throw "Process $ProcessId no longer matches the launcher record."
}

$owned = [Collections.Generic.HashSet[int]]::new()
$null = $owned.Add($ProcessId)
$snapshot = @(Get-CimInstance Win32_Process | Sort-Object CreationDate)
foreach ($entry in $snapshot) {
    if ($owned.Contains([int]$entry.ParentProcessId) -and $entry.CreationDate -ge $process.StartTime) {
        $null = $owned.Add([int]$entry.ProcessId)
    }
}

Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;

public static class ManagedConsole {
    [DllImport("kernel32.dll", SetLastError = true)] public static extern bool AttachConsole(uint processId);
    [DllImport("kernel32.dll", SetLastError = true)] public static extern bool FreeConsole();
    [DllImport("kernel32.dll", SetLastError = true)] public static extern uint GetConsoleProcessList(uint[] list, uint size);
    [DllImport("kernel32.dll", SetLastError = true)] public static extern bool SetConsoleCtrlHandler(IntPtr handler, bool add);
    [DllImport("kernel32.dll", SetLastError = true)] public static extern bool GenerateConsoleCtrlEvent(uint signal, uint group);
}
'@

$null = [ManagedConsole]::FreeConsole()
if (![ManagedConsole]::AttachConsole([uint32]$ProcessId)) {
    throw "Managed process $ProcessId does not have an accessible console."
}
try {
    $attached = [uint32[]]::new(64)
    $count = [ManagedConsole]::GetConsoleProcessList($attached, $attached.Length)
    if ($count -eq 0 -or $count -gt $attached.Length -or $ProcessId -notin $attached) {
        throw 'The target console identity could not be verified.'
    }
    for ($index = 0; $index -lt $count; $index++) {
        if ($attached[$index] -ne $PID -and !$owned.Contains([int]$attached[$index])) {
            throw 'The target console also contains another process.'
        }
    }
    if (![ManagedConsole]::SetConsoleCtrlHandler([IntPtr]::Zero, $true) -or
        ![ManagedConsole]::GenerateConsoleCtrlEvent(0, 0)) {
        throw "Could not send a shutdown signal to process $ProcessId."
    }
    if (!$process.WaitForExit(25000)) { throw "Process $ProcessId has not completed graceful shutdown." }
} finally {
    $null = [ManagedConsole]::FreeConsole()
}
