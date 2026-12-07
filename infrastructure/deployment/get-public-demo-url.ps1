$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'public-demo-common.ps1')
$launch = Read-PublicDemoLaunch
if (!(Get-PublicDemoProcess $launch)) { throw 'The public demo supervisor is stopped. Use start-public-demo.ps1.' }
$run = Get-PublicDemoRun $launch
if ($run -and (Test-Path -LiteralPath (Join-Path $run 'stop'))) { throw 'The public demo is stopping.' }
$publication = Read-PublicDemoPublication $run
if (!$publication) { throw 'The demo is still starting. The URL is published after the signed reviewer checks.' }
if (!(Test-PublicDemoHttps $publication)) {
    throw 'The published endpoint failed the public health or issuer check. Use the status and stop/start scripts.'
}
$publication.url
