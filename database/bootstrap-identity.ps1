param(
    [Parameter(Mandatory)]
    [ValidateLength(1,255)]
    [ValidatePattern('^\S+$')]
    [string]$Subject,
    [Parameter(Mandatory)]
    [ValidateLength(1,120)]
    [ValidatePattern('\S')]
    [string]$DisplayName,
    [string]$Issuer = 'http://127.0.0.1:8180/realms/warehouseos',
    [string]$PostgresBin = (Join-Path $env:ProgramFiles 'PostgreSQL\18\bin')
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$databaseMatch = [regex]::Match([string]$env:WAREHOUSE_DB_URL, '^jdbc:postgresql://127\.0\.0\.1:55432/(warehouse_os(?:_test)?)$')
if (-not $databaseMatch.Success -or -not $env:WAREHOUSE_MIGRATION_PASSWORD) {
    throw 'Start the project PostgreSQL cluster in this terminal and apply its migrations first.'
}
$databaseName = $databaseMatch.Groups[1].Value
$issuerUrl = [uri]$Issuer
if (-not $issuerUrl.IsAbsoluteUri -or $issuerUrl.Scheme -notin @('http','https') -or
    $Issuer.Length -gt 512 -or $Issuer.EndsWith('/')) {
    throw 'Supply the same OIDC issuer URL configured in the backend, without a trailing slash.'
}

$previousPassword = $env:PGPASSWORD
$psql = Join-Path $PostgresBin 'psql.exe'
$psqlOptions = @('-X','-q','-w','-h','127.0.0.1','-p','55432','-d',$databaseName,
    '-U',$env:WAREHOUSE_MIGRATION_USER,'-v','ON_ERROR_STOP=1','-v',"subject=$Subject",'-v',"issuer=$Issuer",
    '-v',"display_name=$DisplayName",'-At')
try {
    $env:PGPASSWORD = $env:WAREHOUSE_MIGRATION_PASSWORD
    $result = @'
BEGIN;
LOCK TABLE iam.user_role IN SHARE ROW EXCLUSIVE MODE;
SELECT EXISTS (
    SELECT 1 FROM iam.user_role grant_role
    JOIN iam.role_master role ON role.id = grant_role.role_id
    JOIN iam.user_profile actor ON actor.id = grant_role.user_id
    WHERE actor.enabled AND role.code = 'PLATFORM_ADMIN'
      AND (actor.issuer, actor.subject) <> (:'issuer', :'subject')
) AS already_bootstrapped \gset
\if :already_bootstrapped
    ROLLBACK;
    \echo An active platform administrator already exists. Use the IAM screen for additional grants.
\else
    INSERT INTO iam.user_profile (issuer, subject, display_name)
    VALUES (:'issuer', :'subject', :'display_name') ON CONFLICT (issuer, subject) DO NOTHING;
    INSERT INTO iam.user_role (user_id, role_id, scope)
    SELECT actor.id, role.id, 'GLOBAL' FROM iam.user_profile actor CROSS JOIN iam.role_master role
    WHERE actor.issuer = :'issuer' AND actor.subject = :'subject' AND actor.enabled AND actor.kind = 'PERSON'
      AND role.code = 'PLATFORM_ADMIN'
    ON CONFLICT (user_id, role_id, tenant_id, warehouse_id) DO NOTHING;
    COMMIT;
\endif
SELECT EXISTS (
    SELECT 1 FROM iam.user_role grant_role
    JOIN iam.role_master role ON role.id = grant_role.role_id
    JOIN iam.user_profile actor ON actor.id = grant_role.user_id
    WHERE actor.enabled AND actor.kind = 'PERSON' AND role.code = 'PLATFORM_ADMIN'
      AND actor.issuer = :'issuer' AND actor.subject = :'subject'
);
'@ | & $psql @psqlOptions
    if ($LASTEXITCODE -ne 0 -or 't' -notin $result) {
        throw 'The requested Keycloak subject did not receive the initial platform role. Confirm the subject and existing grants.'
    }
    Write-Output 'Platform access is ready for this Keycloak subject.'
} finally {
    $env:PGPASSWORD = $previousPassword
}
