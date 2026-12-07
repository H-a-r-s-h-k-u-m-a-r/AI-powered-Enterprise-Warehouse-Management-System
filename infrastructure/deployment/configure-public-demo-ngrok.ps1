[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Domain,
    [string]$NgrokExe,
    [SecureString]$Authtoken
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'public-demo-common.ps1')
$origin = ConvertTo-PublicDemoNgrokOrigin $Domain
if (!$NgrokExe) { $NgrokExe = $PublicDemoNgrokExe }
$exe = (Resolve-Path -LiteralPath $NgrokExe).Path
$signature = Get-AuthenticodeSignature -LiteralPath $exe
$publisher = if ($signature.SignerCertificate) {
    $signature.SignerCertificate.GetNameInfo([Security.Cryptography.X509Certificates.X509NameType]::SimpleName, $false)
}
if ($signature.Status -ne 'Valid' -or $publisher -notin @('ngrok, Inc.', 'ngrok LLC')) {
    throw 'Expected an official ngrok executable with a valid Windows signature.'
}

Initialize-PublicDemoControl
$entered = !$Authtoken
if ($entered) { $Authtoken = Read-Host 'Paste the ngrok agent authtoken' -AsSecureString }
try {
    if ($Authtoken.Length -lt 20 -or $Authtoken.Length -gt 512) { throw 'The ngrok agent authtoken has an invalid length.' }
    $profile = [ordered]@{
        origin = $origin
        executable = $exe
        sha256 = (Get-FileHash -LiteralPath $exe -Algorithm SHA256).Hash
        encryptedAuthtoken = $Authtoken | ConvertFrom-SecureString
    }
    $pending = Join-Path $PublicDemoControl ("ngrok-" + [Guid]::NewGuid().ToString('N') + '.tmp')
    $profile | ConvertTo-Json | Set-Content -LiteralPath $pending -Encoding UTF8
    if (Test-Path -LiteralPath $PublicDemoNgrokConfig) {
        [IO.File]::Replace($pending, $PublicDemoNgrokConfig, [NullString]::Value)
    } else {
        [IO.File]::Move($pending, $PublicDemoNgrokConfig)
    }
} finally {
    if ($entered) { $Authtoken.Dispose() }
}
"Saved the ngrok profile for $origin under the current Windows account."
