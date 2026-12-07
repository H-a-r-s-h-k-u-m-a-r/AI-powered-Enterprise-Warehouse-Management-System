[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$BackendJar,
    [ValidateRange(1024,65535)][int]$BackendPort = 8082,
    [ValidateRange(1024,65535)][int]$FrontendPort = 5173,
    [ValidateRange(1024,65535)][int]$KeycloakPort = 8180,
    [ValidateRange(1024,65535)][int]$AiPort = 8093,
    [ValidatePattern('^[a-z][a-z0-9-]{1,39}$')][string]$Realm = 'warehouseos',
    [ValidatePattern('^[a-zA-Z0-9-]{1,32}$')][string]$Instance = 'development',
    [string]$KeycloakHome = '.local/keycloak/keycloak-26.8.2',
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$PythonPath = (Join-Path $PSScriptRoot 'ai-engine/.venv/Scripts/python.exe'),
    [string]$PostgresBin = (Join-Path $env:ProgramFiles 'PostgreSQL/18/bin'),
    [string]$GeminiCredentialFile,
    [ValidatePattern('^gemini-[a-z0-9][a-z0-9.-]{2,79}$')][string]$GeminiModel = 'gemini-3.1-flash-lite',
    [switch]$TestDatabase,
    [switch]$Ai,
    [switch]$OperationsWorker,
    [switch]$Open
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'scripts/warehouseos-local.ps1')
if ((@($BackendPort,$FrontendPort,$KeycloakPort,$AiPort,55432) | Sort-Object -Unique).Count -ne 5) {
    throw 'Choose distinct ports for WarehouseOS services.'
}
if (!$JavaHome) { $JavaHome = Join-Path $env:ProgramFiles 'Java/jdk-21' }
$java = Join-Path $JavaHome 'bin/java.exe'
$node = (Get-Command node.exe).Source
if ($GeminiCredentialFile -and !$Ai) { throw 'Use -Ai to configure the local Gemini adapter.' }
$python = if ($Ai) { (Resolve-Path -LiteralPath $PythonPath).Path }
$geminiCredential = if ($GeminiCredentialFile) { (Resolve-Path -LiteralPath $GeminiCredentialFile).Path }
$keycloak = (Resolve-Path -LiteralPath $KeycloakHome).Path
$frontend = Join-Path $PSScriptRoot 'frontend'
$jar = (Resolve-Path -LiteralPath $BackendJar).Path
if (!(Test-Path -LiteralPath $java) -or !(Test-Path -LiteralPath (Join-Path $PostgresBin 'pg_ctl.exe')) -or
    !(Test-Path -LiteralPath (Join-Path $frontend 'node_modules/vite/bin/vite.js')) -or
    !(Test-Path -LiteralPath (Join-Path $keycloak 'bin/kc.bat')) -or ($Ai -and !(Test-Path -LiteralPath $python))) {
    throw 'Install or configure Java 21, PostgreSQL, Keycloak and frontend dependencies first. AI also needs the prepared Python venv.'
}
$javac = & (Join-Path $JavaHome 'bin/javac.exe') -version
if ($LASTEXITCODE -ne 0 -or $javac -notmatch '^javac 21(?:\.|\s|$)') { throw 'Set JavaHome to JDK 21.' }
$nodeVersion = [version]((& $node --version).TrimStart('v'))
if (!(($nodeVersion.Major -eq 20 -and $nodeVersion.Minor -ge 19) -or $nodeVersion -ge [version]'22.12')) {
    throw 'The frontend requires Node.js 20.19 or 22.12 and later supported versions.'
}

$services = [ordered]@{Keycloak=$KeycloakPort;Backend=$BackendPort;Frontend=$FrontendPort}
if ($Ai) { $services['AI'] = $AiPort }
$owners = @{}
foreach ($service in $services.Keys) {
    $owner = Get-WarehouseOwner $services[$service]
    if ($owner) {
        if (!(Test-WarehouseReady $service "http://127.0.0.1:$($services[$service])" $Realm)) {
            throw "Port $($services[$service]) is owned by PID $($owner.Id) without expected $service readiness."
        }
        $owners[$service] = $owner
    }
}
if ($Ai -and ($owners.ContainsKey('Backend') -or $owners.ContainsKey('AI'))) {
    throw 'Starting the AI engine requires an available backend and AI port for sharing a fresh internal token.'
}
if ($TestDatabase -and ($owners.ContainsKey('Backend') -or $owners.ContainsKey('Frontend') -or $Realm -ne 'warehouseos-test')) {
    throw 'Test startup requires warehouseos-test and free backend and frontend ports.'
}
$memory = Get-CimInstance Win32_OperatingSystem
if ($owners.Count -lt $services.Count -and $memory.FreePhysicalMemory -lt 524288) {
    Write-Warning ("Available memory is {0} MiB. Startup may take longer while Windows pages memory." -f [math]::Floor($memory.FreePhysicalMemory / 1024))
}
$state = Get-WarehouseStatePath $Instance
$null = New-Item -ItemType Directory -Path $state -Force
$lock = [IO.File]::Open((Join-Path $state 'operation.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
$logs = Join-Path $state ([guid]::NewGuid().ToString('N'))
$records = [Collections.Generic.List[object]]::new()

function Register-Process($Name, $Port, $Process, [bool]$Managed, $LogDirectory) {
    $records.Add([pscustomobject]@{Name=$Name;Port=$Port;ProcessId=$Process.Id;Managed=$Managed;
        StartedTicks=$Process.StartTime.ToUniversalTime().Ticks.ToString();Logs=$LogDirectory;Realm=$Realm})
    Save-WarehouseState $state $records.ToArray()
}

function Start-WarehouseChild($Name, $Executable, $Arguments, $WorkingDirectory) {
    $process = Start-Process -FilePath $Executable -ArgumentList $Arguments -WorkingDirectory $WorkingDirectory -WindowStyle Hidden `
        -PassThru -RedirectStandardOutput (Join-Path $logs "$Name.log") -RedirectStandardError (Join-Path $logs "$Name-error.log")
    Register-Process $Name $services[$Name] $process $true $logs
    Wait-WarehouseReady $Name $services[$Name] $Realm $process
}

try {
    $old = @(Read-WarehouseState $state)
    foreach ($entry in $old) {
        if ($entry.Managed -and (Get-WarehouseTrackedProcess $entry)) {
            throw "Instance '$Instance' already has managed services. Check status or stop that instance before relaunching."
        }
    }
    $null = New-Item -ItemType Directory -Path $logs
    $pgData = Join-Path $PSScriptRoot '.local/postgres-dev/data'
    $pgCtl = Join-Path $PostgresBin 'pg_ctl.exe'
    $pg = Get-WarehouseOwner 55432
    if ($pg) {
        & $pgCtl status -D $pgData | Out-Null
        if ($LASTEXITCODE -ne 0 -or $pg.ProcessName -ne 'postgres' -or
            (Get-Content -LiteralPath (Join-Path $pgData 'postmaster.pid') -TotalCount 1) -ne "$($pg.Id)") {
            throw 'Port 55432 belongs to an unrelated listener.'
        }
    }
    $marker = if ($TestDatabase) { 'provisioned-test' } else { 'provisioned' }
    if (!(Test-Path -LiteralPath (Join-Path $PSScriptRoot ".local/postgres-dev/$marker"))) {
        throw 'Provision the designated local PostgreSQL database first. The launcher uses its existing schema.'
    }
    & (Join-Path $PSScriptRoot 'database/local-postgres.ps1') -Action Start -PostgresBin $PostgresBin -TestDatabase:$TestDatabase
    Register-Process 'PostgreSQL' 55432 (Get-WarehouseOwner 55432) (!$pg) (Join-Path $PSScriptRoot '.local/postgres-dev')
    $runtimePassword = $env:WAREHOUSE_DB_PASSWORD
    $diagnosticsPassword = $env:WAREHOUSE_DIAGNOSTICS_PASSWORD
    Remove-Item Env:WAREHOUSE_DB_PASSWORD,Env:WAREHOUSE_DIAGNOSTICS_PASSWORD,Env:WAREHOUSE_MIGRATION_USER,Env:WAREHOUSE_MIGRATION_PASSWORD,Env:KC_BOOTSTRAP_ADMIN_PASSWORD,Env:KC_BOOTSTRAP_ADMIN_USERNAME -ErrorAction SilentlyContinue

    foreach ($service in @('Keycloak','Backend','Frontend')) {
        if ($owners.ContainsKey($service)) { Register-Process $service $services[$service] $owners[$service] $false $null }
    }
    $keycloakOrigin = "http://127.0.0.1:$KeycloakPort"
    if (!$owners.ContainsKey('Keycloak')) {
        $env:JAVA_HOME = $JavaHome
        $env:JAVA = $java
        $env:JAVA_OPTS_KC_HEAP = '-Xms128m -Xmx512m'
        Start-WarehouseChild 'Keycloak' $env:ComSpec "/d /c bin\kc.bat start-dev --http-host=127.0.0.1 --http-port=$KeycloakPort --hostname=$keycloakOrigin" $keycloak
    }

    $env:WAREHOUSE_OIDC_ISSUER = "$keycloakOrigin/realms/$Realm"
    $env:WAREHOUSE_OIDC_AUDIENCE = 'warehouseos-api'
    $env:WAREHOUSE_OPERATIONS_WORKER_ENABLED = "$([bool]$OperationsWorker)".ToLowerInvariant()
    if ($OperationsWorker -and !$env:WAREHOUSE_OPERATIONS_HOST_CODE) { $env:WAREHOUSE_OPERATIONS_HOST_CODE = 'LOCAL' }
    if ($Ai) {
        $env:WAREHOUSE_COPILOT_ENGINE_PORT = "$AiPort"
        $bytes = New-Object byte[] 32
        $random = [Security.Cryptography.RandomNumberGenerator]::Create()
        try { $random.GetBytes($bytes) } finally { $random.Dispose() }
        $env:WAREHOUSE_COPILOT_INTERNAL_TOKEN = [BitConverter]::ToString($bytes).Replace('-', '')
        $env:WAREHOUSE_COPILOT_GEMINI_ENABLED = "$([bool]$geminiCredential)".ToLowerInvariant()
        try {
            if ($geminiCredential) {
                $encrypted = (Get-Content -Raw -LiteralPath $geminiCredential).Trim()
                if ($encrypted -notmatch '^[0-9a-f]{100,}$') { throw 'Expected the Windows DPAPI-protected Gemini credential.' }
                $secret = ConvertTo-SecureString -String $encrypted
                try { $env:WAREHOUSE_COPILOT_GEMINI_KEY = [Net.NetworkCredential]::new('', $secret).Password }
                finally { $secret.Dispose() }
                $env:WAREHOUSE_COPILOT_GEMINI_MODEL = $GeminiModel
            }
            Start-WarehouseChild 'AI' $python "-m uvicorn warehouse_copilot.service:app_factory --factory --host 127.0.0.1 --port $AiPort --no-access-log" (Join-Path $PSScriptRoot 'ai-engine')
            if ($geminiCredential) {
                $health = Invoke-RestMethod -Uri "http://127.0.0.1:$AiPort/internal/health" -TimeoutSec 5 `
                    -Headers @{Authorization="Bearer $env:WAREHOUSE_COPILOT_INTERNAL_TOKEN"}
                if (!$health.external_available) { throw 'The local AI engine did not enable the configured Gemini adapter.' }
            }
        } finally {
            Remove-Item Env:WAREHOUSE_COPILOT_GEMINI_KEY,Env:WAREHOUSE_COPILOT_GEMINI_MODEL,Env:WAREHOUSE_COPILOT_GEMINI_ENABLED -ErrorAction SilentlyContinue
        }
    }
    if (!$owners.ContainsKey('Backend')) {
        $runtimeJar = Join-Path $logs 'warehouseos.jar'
        Copy-Item -LiteralPath $jar -Destination $runtimeJar
        if ((Get-FileHash -LiteralPath $jar).Hash -ne (Get-FileHash -LiteralPath $runtimeJar).Hash) {
            throw 'The backend runtime copy failed checksum verification.'
        }
        $env:WAREHOUSE_DB_PASSWORD = $runtimePassword
        $env:WAREHOUSE_DIAGNOSTICS_PASSWORD = $diagnosticsPassword
        try {
            Start-WarehouseChild 'Backend' $java "-XX:ActiveProcessorCount=2 -Xms96m -Xmx384m -jar warehouseos.jar --server.port=$BackendPort --spring.profiles.active=local --spring.flyway.enabled=false --server.shutdown=graceful" $logs
        } finally {
            Remove-Item Env:WAREHOUSE_DB_PASSWORD,Env:WAREHOUSE_DIAGNOSTICS_PASSWORD,Env:WAREHOUSE_COPILOT_INTERNAL_TOKEN -ErrorAction SilentlyContinue
        }
    }
    if (!$owners.ContainsKey('Frontend')) {
        $env:WAREHOUSE_BACKEND_ORIGIN = "http://127.0.0.1:$BackendPort"
        $env:VITE_WAREHOUSE_OIDC_URL = $keycloakOrigin
        $env:VITE_WAREHOUSE_OIDC_REALM = $Realm
        $env:VITE_WAREHOUSE_OIDC_CLIENT = 'warehouseos-web'
        Start-WarehouseChild 'Frontend' $node "node_modules/vite/bin/vite.js --port $FrontendPort --strictPort" $frontend
    }
    & (Join-Path $PSScriptRoot 'status-warehouseos.ps1') -Instance $Instance
    if ($Open) { Start-Process "http://127.0.0.1:$FrontendPort/" }
} finally {
    Remove-Item Env:WAREHOUSE_DB_PASSWORD,Env:WAREHOUSE_DIAGNOSTICS_PASSWORD,Env:WAREHOUSE_COPILOT_INTERNAL_TOKEN -ErrorAction SilentlyContinue
    $lock.Dispose()
}
