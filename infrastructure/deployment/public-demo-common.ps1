$PublicDemoRepo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$PublicDemoRoot = Join-Path $env:LOCALAPPDATA 'WarehouseOS'
$PublicDemoControl = Join-Path $PublicDemoRoot 'public-controller'
$PublicDemoLaunch = Join-Path $PublicDemoControl 'launch.json'
$PublicDemoCredential = Join-Path $PublicDemoControl 'reviewer-password.dpapi'
$PublicDemoNgrokConfig = Join-Path $PublicDemoControl 'ngrok.json'
$PublicDemoCheckpoint = Join-Path $PublicDemoControl 'verified-demo.json'
$PublicDemoNgrokExe = Join-Path $PublicDemoControl 'tools/ngrok.exe'
$PublicDemoTaskName = 'WarehouseOS Public Demo (ngrok)'

function ConvertTo-PublicDemoNgrokOrigin([string]$Domain) {
    $normalized = $Domain.Trim().ToLowerInvariant()
    if ($normalized -notmatch '^(?:https://)?([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.ngrok-free\.(?:app|dev))/?$') {
        throw 'Use the account-assigned ngrok-free.app or ngrok-free.dev hostname.'
    }
    "https://$($Matches[1])"
}

function Read-PublicDemoNgrok {
    if (!(Test-Path -LiteralPath $PublicDemoNgrokConfig -PathType Leaf)) {
        throw 'Configure the free ngrok domain and credential with configure-public-demo-ngrok.ps1 first.'
    }
    $config = Get-Content -LiteralPath $PublicDemoNgrokConfig -Raw | ConvertFrom-Json
    if ($config.origin -cne (ConvertTo-PublicDemoNgrokOrigin $config.origin) -or
        $config.sha256 -notmatch '^[a-fA-F0-9]{64}$' -or $config.encryptedAuthtoken -notmatch '^[0-9a-f]{100,}$') {
        throw 'The protected ngrok profile is invalid. Run configure-public-demo-ngrok.ps1 again.'
    }
    $config
}

function Initialize-PublicDemoControl {
    New-Item -ItemType Directory -Path $PublicDemoControl -Force | Out-Null
    $sid = [System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    & icacls.exe $PublicDemoControl /inheritance:r /grant:r "*${sid}:(OI)(CI)F" '*S-1-5-18:(OI)(CI)F' | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not protect the public demo controller directory.' }
}

function Read-PublicDemoLaunch {
    param([switch]$AllowOtherCheckout)
    if (Test-Path -LiteralPath $PublicDemoLaunch) {
        $launch = Get-Content -LiteralPath $PublicDemoLaunch -Raw | ConvertFrom-Json
        if ($launch.repository -ne $PublicDemoRepo -and !$AllowOtherCheckout) {
            throw 'The public demo belongs to a different checkout.'
        }
        $launch
    }
}

function Get-PublicDemoProcess($Launch) {
    if ($null -eq $Launch) { return }
    $process = Get-Process -Id $Launch.pid -ErrorAction SilentlyContinue
    if (!$process -or $process.ProcessName -ne 'python') { return }
    $started = if ($Launch.started -is [DateTime]) { $Launch.started.ToUniversalTime() }
               else { [DateTimeOffset]::Parse($Launch.started).UtcDateTime }
    if ($process.StartTime.ToUniversalTime() -eq $started) { $process }
}

function Get-PublicDemoRun($Launch) {
    if ($null -eq $Launch) { return }
    $id = $Launch.runId
    if (!$id -and (Test-Path -LiteralPath $Launch.stdout)) {
        $line = Get-Content -LiteralPath $Launch.stdout -TotalCount 1
        if ($line -match '^Demo evidence directory .*[\\/]demo-([0-9a-f]{12})$') { $id = $Matches[1] }
    }
    if ($id -match '^[0-9a-f]{12}$') {
        $run = Join-Path $PublicDemoRoot "demo-$id"
        $item = Get-Item -LiteralPath $run -ErrorAction SilentlyContinue
        if ($item -and $item.PSIsContainer -and !($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            $item.FullName
        }
    }
}

function Read-PublicDemoPublication($Run) {
    if ($Run) {
        $path = Join-Path $Run 'public.json'
        if (Test-Path -LiteralPath $path) {
            $publication = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json
            if ($publication.url -notmatch '^https://[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.(?:trycloudflare\.com|ngrok-free\.(?:app|dev))$') {
                throw 'Public demo metadata contains an invalid HTTPS tunnel URL.'
            }
            $publication
        }
    }
}

function Get-PublicDemoNgrokDocument([string]$Origin, [string]$Path) {
    $lines = @(& curl.exe --ipv4 --silent --fail --connect-timeout 5 --max-time 8 `
        --header 'ngrok-skip-browser-warning: 1' --write-out '\n%{http_code}' "$Origin$Path")
    if ($LASTEXITCODE -ne 0 -or $lines.Count -lt 2 -or $lines[-1] -cne '200') {
        throw "The ngrok HTTPS check failed for $Path."
    }
    $lines[0..($lines.Count - 2)] -join "`n"
}

function Test-PublicDemoHttps($Publication) {
    try {
        $origin = $Publication.url
        if ($origin -match '\.ngrok-free\.(?:app|dev)$') {
            # Use the same verified IP family as the public acceptance checks on Windows.
            $landing = Get-PublicDemoNgrokDocument $origin '/'
            $health = Get-PublicDemoNgrokDocument $origin '/actuator/health' | ConvertFrom-Json
            $oidc = Get-PublicDemoNgrokDocument $origin '/realms/warehouseos/.well-known/openid-configuration' | ConvertFrom-Json
            return ($landing -like '*<title>WarehouseOS</title>*' -and $health.status -eq 'UP' -and
                $oidc.issuer -ceq "$origin/realms/warehouseos")
        }
        $landing = Invoke-WebRequest -Uri "$origin/" -TimeoutSec 8 -MaximumRedirection 0 `
            -UseBasicParsing -ErrorAction Stop
        $health = Invoke-RestMethod -Uri "$origin/actuator/health" -TimeoutSec 8 -MaximumRedirection 0 -ErrorAction Stop
        $oidc = Invoke-RestMethod -Uri "$origin/realms/warehouseos/.well-known/openid-configuration" `
            -TimeoutSec 8 -MaximumRedirection 0 -ErrorAction Stop
        $landing.StatusCode -eq 200 -and $landing.Content -like '*<title>WarehouseOS</title>*' -and
            $health.status -eq 'UP' -and $oidc.issuer -ceq "$origin/realms/warehouseos"
    } catch {
        $false
    }
}
