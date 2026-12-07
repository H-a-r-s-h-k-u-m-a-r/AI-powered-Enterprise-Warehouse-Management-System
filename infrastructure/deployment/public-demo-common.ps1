$PublicDemoRepo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$PublicDemoRoot = Join-Path $env:LOCALAPPDATA 'WarehouseOS'
$PublicDemoControl = Join-Path $PublicDemoRoot 'public-controller'
$PublicDemoLaunch = Join-Path $PublicDemoControl 'launch.json'
$PublicDemoCredential = Join-Path $PublicDemoControl 'reviewer-password.dpapi'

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
            if ($publication.url -notmatch '^https://[a-z0-9-]+\.trycloudflare\.com$') {
                throw 'Public demo metadata contains an invalid Quick Tunnel URL.'
            }
            $publication
        }
    }
}

function Test-PublicDemoHttps($Publication) {
    try {
        $origin = $Publication.url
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
