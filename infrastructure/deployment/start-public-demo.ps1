[CmdletBinding()]
param(
    [ValidateSet('ngrok','cloudflare')][string]$Provider = 'ngrok',
    [string]$ArtifactsRoot,
    [string]$FrontendDist,
    [string]$BackendJar,
    [string]$ReviewerCredentialFile,
    [switch]$AdoptStoppedController,
    [switch]$CaptureTraining,
    [switch]$FreshSynthetic,
    [switch]$Monitor,
    [ValidateRange(0, 1200)][int]$WaitSeconds = 0
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'public-demo-common.ps1')
Initialize-PublicDemoControl
$startupLog = Join-Path $PublicDemoControl 'scheduled-startup.log'
if ($Monitor) {
    Add-Content -LiteralPath $startupLog -Encoding utf8 -Value "$(Get-Date -Format o) Scheduled launcher invoked."
    if ($Provider -eq 'ngrok' -and !(Test-Path -LiteralPath $PublicDemoNgrokConfig -PathType Leaf)) {
        $message = 'Automatic startup is waiting for this Windows user to configure ngrok.'
        Add-Content -LiteralPath $startupLog -Encoding utf8 -Value "$(Get-Date -Format o) $message"
        $message
        return
    }
}
try {
    $ngrok = if ($Provider -eq 'ngrok') { Read-PublicDemoNgrok }
} catch {
    if ($Monitor) {
        Add-Content -LiteralPath $startupLog -Encoding utf8 -Value "$(Get-Date -Format o) Could not read the protected ngrok profile. Run configure-public-demo-ngrok.ps1 as this Windows user."
    }
    throw
}

$lockPath = Join-Path $PublicDemoControl 'start.lock'
$lockUntil = [DateTime]::UtcNow.AddSeconds(20)
do {
    try { $lock = [IO.File]::Open($lockPath, 'OpenOrCreate', 'ReadWrite', 'None') }
    catch [IO.IOException] {
        if ([DateTime]::UtcNow -ge $lockUntil) { throw 'Another launcher held the public demo start lock for 20 seconds.' }
        Start-Sleep -Milliseconds 500
    }
} until ($lock)
try {
    $launch = Read-PublicDemoLaunch -AllowOtherCheckout:$AdoptStoppedController
    $process = Get-PublicDemoProcess $launch
    if ($process -and $launch.repository -ne $PublicDemoRepo) {
        throw 'Stop the active public demo from its own checkout before moving the controller.'
    }
    if ($process) {
        $activeProvider = if ($launch.provider) { $launch.provider } else { 'cloudflare' }
        if ($activeProvider -ne $Provider -or ($ngrok -and $launch.origin -cne $ngrok.origin)) {
            throw 'Stop the active public demo before switching its tunnel or hostname.'
        }
    }
    if (!$process) {
        if ($launch -and $launch.repository -eq $PublicDemoRepo) {
            if (!$ArtifactsRoot) { $ArtifactsRoot = $launch.artifactsRoot }
            if (!$FrontendDist) { $FrontendDist = $launch.frontendDist }
            if (!$BackendJar) { $BackendJar = $launch.backendJar }
        }
        if (!$ArtifactsRoot) {
            $ArtifactsRoot = Join-Path $PublicDemoRepo '.local'
            if (!(Test-Path -LiteralPath (Join-Path $ArtifactsRoot 'phase20/caddy.exe'))) {
                $ArtifactsRoot = Join-Path (Split-Path $PublicDemoRepo -Parent) 'Wms  Manager/.local'
            }
        }
        $ArtifactsRoot = (Resolve-Path -LiteralPath $ArtifactsRoot).Path
        if (!$FrontendDist) { $FrontendDist = Join-Path $ArtifactsRoot 'ui-refresh/public-dist' }
        if (!$BackendJar) { $BackendJar = Join-Path $ArtifactsRoot 'phase20/backend/target/warehouseos-0.1.0-SNAPSHOT.jar' }
        if ($ReviewerCredentialFile) {
            $source = (Resolve-Path -LiteralPath $ReviewerCredentialFile).Path
        } else {
            $source = $PublicDemoCredential
        }
        if (!(Test-Path -LiteralPath $source -PathType Leaf)) {
            throw 'Provide -ReviewerCredentialFile with the disposable reviewer DPAPI file for this Windows account.'
        }
        $encrypted = (Get-Content -LiteralPath $source -Raw).Trim()
        if ($encrypted -notmatch '^[0-9a-f]{100,}$') { throw 'Expected a Windows DPAPI-protected reviewer credential.' }
        $python = Join-Path $ArtifactsRoot 'phase19/python-security/Scripts/python.exe'
        $paths = [ordered]@{
            java = 'C:/Program Files/Java/jdk-21/bin/java.exe'
            python = $python
            'postgres-bin' = 'C:/Program Files/PostgreSQL/18/bin'
            keycloak = Join-Path $ArtifactsRoot 'keycloak/keycloak-26.8.2.zip'
            caddy = Join-Path $ArtifactsRoot 'phase20/caddy.exe'
            jar = $BackendJar
            dist = $FrontendDist
        }
        $runId = [Guid]::NewGuid().ToString('N').Substring(0, 12)
        $arguments = @('-u', (Join-Path $PSScriptRoot 'windows-demo.py'), '--public-reviewer',
            '--schema-version', '79', '--run-id', $runId)
        if ($CaptureTraining) { $arguments += '--capture-training' }
        if ($ngrok) {
            $paths['ngrok'] = $ngrok.executable
            $arguments += '--ngrok-origin', $ngrok.origin, '--ngrok-sha256', $ngrok.sha256
            if (!$FreshSynthetic -and (Test-Path -LiteralPath $PublicDemoCheckpoint -PathType Leaf)) {
                $checkpoint = Get-Content -LiteralPath $PublicDemoCheckpoint -Raw | ConvertFrom-Json
                if ($checkpoint.runId -cnotmatch '^[a-f0-9]{12}$' -or $checkpoint.sha256 -cnotmatch '^[a-f0-9]{64}$' -or
                    $checkpoint.origin -cne $ngrok.origin) { throw 'The verified demo checkpoint does not match this ngrok profile.' }
                $arguments += '--restore-run', $checkpoint.runId, '--restore-sha256', $checkpoint.sha256
            }
        } else {
            $paths['cloudflared'] = Join-Path $ArtifactsRoot 'phase20/cloudflared.exe'
        }
        $secure = $encrypted | ConvertTo-SecureString -ErrorAction Stop
        try {
            foreach ($path in $paths.GetEnumerator()) {
                $arguments += "--$($path.Key)", (Resolve-Path -LiteralPath $path.Value).Path
            }
            if (!(Test-Path -LiteralPath (Join-Path $FrontendDist 'index.html') -PathType Leaf)) {
                throw 'The deployed React build is missing index.html.'
            }
            if ($source -ne $PublicDemoCredential) { Copy-Item -LiteralPath $source -Destination $PublicDemoCredential }
            $previousUser = $env:WAREHOUSE_DEMO_PUBLIC_USERNAME
            $previousPassword = $env:WAREHOUSE_DEMO_PUBLIC_PASSWORD
            $previousNgrokToken = $env:NGROK_AUTHTOKEN
            try {
                if ($ngrok) {
                    $tunnelSecret = $ngrok.encryptedAuthtoken | ConvertTo-SecureString -ErrorAction Stop
                    try { $env:NGROK_AUTHTOKEN = [Net.NetworkCredential]::new('', $tunnelSecret).Password }
                    finally { $tunnelSecret.Dispose() }
                }
                $env:WAREHOUSE_DEMO_PUBLIC_USERNAME = 'GFG_user'
                $env:WAREHOUSE_DEMO_PUBLIC_PASSWORD = [Net.NetworkCredential]::new('', $secure).Password
                $stdout = Join-Path $PublicDemoControl "$runId.log"
                $stderr = Join-Path $PublicDemoControl "$runId.err"
                $quoted = ($arguments | ForEach-Object { '"' + ($_ -replace '(\\+)$', '$1$1') + '"' }) -join ' '
                $process = Start-Process -FilePath $python -ArgumentList $quoted -WorkingDirectory $PublicDemoRepo `
                    -WindowStyle Hidden -RedirectStandardOutput $stdout -RedirectStandardError $stderr -PassThru
                $launch = [ordered]@{
                    pid = $process.Id
                    started = $process.StartTime.ToUniversalTime().ToString('o')
                    runId = $runId
                    repository = $PublicDemoRepo
                    provider = $Provider
                    origin = $ngrok.origin
                    artifactsRoot = $ArtifactsRoot
                    frontendDist = (Resolve-Path -LiteralPath $FrontendDist).Path
                    backendJar = (Resolve-Path -LiteralPath $BackendJar).Path
                    stdout = $stdout
                    stderr = $stderr
                }
                $next = Join-Path $PublicDemoControl 'launch.tmp'
                $launch | ConvertTo-Json | Set-Content -LiteralPath $next -Encoding utf8
                if (Test-Path -LiteralPath $PublicDemoLaunch) {
                    [IO.File]::Replace($next, $PublicDemoLaunch, (Join-Path $PublicDemoControl 'launch.previous.json'))
                } else {
                    [IO.File]::Move($next, $PublicDemoLaunch)
                }
            } finally {
                $env:WAREHOUSE_DEMO_PUBLIC_USERNAME = $previousUser
                $env:WAREHOUSE_DEMO_PUBLIC_PASSWORD = $previousPassword
                $env:NGROK_AUTHTOKEN = $previousNgrokToken
            }
        } finally {
            $secure.Dispose()
        }
    }
} catch {
    if ($Monitor) {
        Add-Content -LiteralPath $startupLog -Encoding utf8 -Value "$(Get-Date -Format o) Launcher setup failed ($($_.Exception.GetType().Name))."
    }
    throw
} finally {
    $lock.Dispose()
}

if ($Monitor) {
    Add-Content -LiteralPath $startupLog -Encoding utf8 -Value "$(Get-Date -Format o) Monitoring run $($launch.runId), supervisor $($process.Id)."
    $process.WaitForExit()
    if ($null -ne $process.ExitCode -and $process.ExitCode -ne 0) {
        Add-Content -LiteralPath $startupLog -Encoding utf8 -Value "$(Get-Date -Format o) Run $($launch.runId) exited with code $($process.ExitCode). See its protected error log."
        throw "The public demo exited with code $($process.ExitCode). See $($launch.stderr)."
    }
    return
}

if (!$WaitSeconds) {
    'Public demo supervisor PID {0}. Check readiness with get-public-demo-status.ps1.' -f $process.Id
    return
}
$until = [DateTime]::UtcNow.AddSeconds($WaitSeconds)
do {
    if ($process.HasExited) { throw "The public demo stopped. See $($launch.stderr)." }
    $run = Get-PublicDemoRun $launch
    if ($run -and (Test-Path -LiteralPath (Join-Path $run 'stop'))) { throw 'Public demo shutdown was requested.' }
    $publication = Read-PublicDemoPublication $run
    if ($publication -and (Test-PublicDemoHttps $publication)) {
        $publication.url
        return
    }
    Start-Sleep -Seconds 2
} while ([DateTime]::UtcNow -lt $until)
if ($publication) {
    throw "The demo published its reviewer manifest, but public HTTPS or issuer readiness did not recover within the wait window. See $($launch.stdout) or run get-public-demo-status.ps1."
}
throw "The demo is still starting. See $($launch.stdout) or run get-public-demo-status.ps1."
