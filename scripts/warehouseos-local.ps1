$script:WarehouseRoot = Split-Path -Parent $PSScriptRoot

function Get-WarehouseStatePath([string]$Name) {
    Join-Path $script:WarehouseRoot ".local/launcher/$Name"
}

function Get-WarehouseOwner([int]$Port) {
    $listeners = @(Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue)
    if (!$listeners) { return $null }
    $loopback = @($listeners | Where-Object LocalAddress -eq '127.0.0.1')
    if ($loopback.Count -ne 1 -or $listeners.Count -ne 1) {
        throw "Port $Port is occupied outside the expected 127.0.0.1 endpoint."
    }
    Get-Process -Id $loopback[0].OwningProcess -ErrorAction Stop
}

function Invoke-WarehouseProbe([string]$Uri) {
    $body = & curl.exe --noproxy '*' --silent --fail --max-time 3 $Uri
    if ($LASTEXITCODE -ne 0) { return $null }
    $body -join "`n"
}

function Test-WarehouseReady([string]$Name, [string]$Origin, [string]$Realm) {
    try {
        switch ($Name) {
            'Keycloak' {
                $issuer = "$Origin/realms/$Realm"
                $document = Invoke-WarehouseProbe "$issuer/.well-known/openid-configuration" | ConvertFrom-Json
                return $document.issuer -eq $issuer -and 'S256' -in $document.code_challenge_methods_supported
            }
            'Backend' {
                $health = Invoke-WarehouseProbe "$Origin/actuator/health" | ConvertFrom-Json
                return $health.status -eq 'UP' -and 'readiness' -in $health.groups
            }
            'Frontend' {
                $index = Invoke-WarehouseProbe "$Origin/"
                return $index -match '<div id="root"' -and (Test-WarehouseReady 'Backend' $Origin $Realm)
            }
            'AI' {
                $token = $env:WAREHOUSE_COPILOT_INTERNAL_TOKEN
                if (!$token) {
                    $protected = & curl.exe --noproxy '*' --silent --max-time 3 "$Origin/internal/health" | ConvertFrom-Json
                    return $protected.code -eq 'INTERNAL_AUTH_REQUIRED'
                }
                $health = Invoke-RestMethod -Uri "$Origin/internal/health" -TimeoutSec 3 -Headers @{Authorization="Bearer $token"}
                return $health.status -eq 'UP'
            }
            default { return $false }
        }
    } catch { return $false }
}

function Wait-WarehouseReady([string]$Name, [int]$Port, [string]$Realm, $Process) {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    while ($watch.Elapsed.TotalSeconds -lt 120) {
        if ($null -ne $Process -and $Process.HasExited) { break }
        if (Test-WarehouseReady $Name "http://127.0.0.1:$Port" $Realm) { return }
        Start-Sleep -Seconds 1
    }
    throw "$Name did not reach readiness on port $Port. See the launcher logs."
}

function Read-WarehouseState([string]$Directory) {
    $file = Join-Path $Directory 'services.json'
    if (Test-Path -LiteralPath $file) { Get-Content -LiteralPath $file -Raw | ConvertFrom-Json }
}

function Save-WarehouseState([string]$Directory, [object[]]$Services) {
    $temp = Join-Path $Directory 'services.next.json'
    ConvertTo-Json -InputObject @($Services) -Depth 5 | Set-Content -LiteralPath $temp -Encoding UTF8
    Move-Item -LiteralPath $temp -Destination (Join-Path $Directory 'services.json') -Force
}

function Get-WarehouseTrackedProcess($Record) {
    $process = Get-Process -Id $Record.ProcessId -ErrorAction SilentlyContinue
    if ($process -and $process.StartTime.ToUniversalTime().Ticks.ToString() -eq $Record.StartedTicks) {
        return $process
    }
}
