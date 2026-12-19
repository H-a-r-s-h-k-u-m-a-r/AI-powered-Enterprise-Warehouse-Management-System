# WarehouseOS deployment

## Hosting and cost

The Phase 20 budget is ₹0. The Windows demo supports an ngrok Free account-assigned HTTPS hostname for a repeatable submission URL. The laptop and demo services must be online to serve it. The existing Cloudflare Quick Tunnel is available as a temporary fallback.

The canonical release uses `cilantro-apple-cardinal.ngrok-free.dev`. [Public WarehouseOS demo](https://cilantro-apple-cardinal.ngrok-free.dev)

| Option | Approximate recurring charge and suitability |
| --- | --- |
| ngrok Free from the existing laptop | ₹0 in hosting fees. Includes one account-assigned development domain, 20,000 HTTP requests and 1 GB outbound per month, and up to three concurrent endpoints. This demo uses one HTTPS endpoint. The assigned URL survives agent restarts. [Free plan limits](https://ngrok.com/docs/pricing-limits/free-plan-limits) |
| Cloudflare Quick Tunnel from the existing laptop | ₹0 in hosting fees. It provides HTTPS without a domain purchase. The laptop and tunnel must stay running. The hostname rotates when the tunnel restarts. Cloudflare documents a 200 in-flight request limit and no SSE support or uptime commitment. [Quick Tunnels](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/) |
| Oracle Always Free Ampere A1 | ₹0 within the Always Free allocation of 1,500 OCPU-hours and 9,000 GB-hours per month, approximately 2 OCPUs and 12 GB. Availability is limited to the tenancy home region and depends on capacity. Oracle may reclaim idle instances. The ARM build, availability in the owner's tenancy and restoration still require verification. [Oracle Always Free compute](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm) |
| Single paid VM | A Hetzner CX33 in the EU with IPv4 lists at €8.99/month before taxes, or roughly €10.69 with VM backups. A DigitalOcean Basic 4 GiB VM lists at US$24/month. The user declined paid hosting. [Hetzner plan pricing](https://docs.hetzner.com/general/infrastructure-and-availability/price-adjustment/) · [IPv4 pricing](https://docs.hetzner.com/general/infrastructure-and-availability/ipv4-pricing/) · [VM backup pricing](https://docs.hetzner.com/cloud/billing/faq/) · [DigitalOcean droplets](https://www.digitalocean.com/pricing/droplets) |
| Managed PostgreSQL | DigitalOcean lists a 1 GiB single database node starting at US$15/month in addition to frontend, Spring, identity and AI compute. [DigitalOcean PostgreSQL pricing](https://docs.digitalocean.com/products/databases/postgresql/details/pricing/) |
| Managed container hosting | Railway lists metered RAM, CPU and persistent storage. Its free 0.5 GB RAM per service and 0.5 GB volume allowances are unsuitable for independently accepting the complete stack. [Railway pricing](https://docs.railway.com/pricing/plans) |

## Windows public demo

The native launcher allocates a new, access-controlled directory under `%LOCALAPPDATA%\WarehouseOS` for each run. It binds PostgreSQL, the identity service, the application, the Python engine and the Caddy origin to loopback. It uses a separate empty PostgreSQL cluster and fresh Keycloak state. It creates synthetic data through signed application APIs. The existing development services, identities and database use separate ports and data directories.

### Set up the ngrok free domain

Sign in to an ngrok Free account and find its assigned `ngrok-free.app` or `ngrok-free.dev` hostname. For the local agent, use the official Windows executable. The setup script checks the ngrok Authenticode signature and records the executable hash. It reads the authtoken through a masked prompt and stores the encrypted profile in `%LOCALAPPDATA%\WarehouseOS\public-controller` with Windows DPAPI. The launcher supplies the plaintext credential only to the ngrok process environment and disables the local inspector. [ngrok dashboard](https://dashboard.ngrok.com/domains) · [Windows download](https://ngrok.com/download/windows?tab=download)

```powershell
.\infrastructure\deployment\configure-public-demo-ngrok.ps1 -Domain '<assigned hostname>'
```

The setup script uses the verified executable at `%LOCALAPPDATA%\WarehouseOS\public-controller\tools\ngrok.exe`. Supply `-NgrokExe` if the signed agent is installed elsewhere. Before changing providers or configured hostnames, stop the existing demo and wait for the status command to report `Stopped`.

### Restart the public reviewer demo on this laptop

Use the same Windows account that owns the existing deployment artifacts and the DPAPI-protected reviewer credential. Open PowerShell in the release checkout and run:

```powershell
.\infrastructure\deployment\start-public-demo.ps1 -Provider ngrok -WaitSeconds 1200
.\infrastructure\deployment\get-public-demo-url.ps1
```

The start script runs the demo in the background. Starting again while the supervisor is running reuses that supervisor. With no wait argument it returns immediately, and the URL command remains unavailable until the public browser and scope checks have passed. The scripts expect the tested release JAR and redesigned, same-origin React build in the existing `.local` artifacts directory of either this checkout or the sibling `Wms  Manager` checkout. Supply `-ArtifactsRoot`, `-FrontendDist`, or `-BackendJar` if those artifacts are elsewhere.

```powershell
.\infrastructure\deployment\get-public-demo-status.ps1
.\infrastructure\deployment\stop-public-demo.ps1
```

If ngrok shows `ERR_NGROK_3200`, check Windows sign-in and demo status. Use the protected tunnel and launch logs to distinguish a startup failure from an interrupted connection. The launcher tries up to three agent registrations with backoff. An active demo checks public health every five minutes. After detecting a failure, it rechecks every 45 seconds and attempts at most three owned-agent replacements for that outage. A new outage budget applies after a successful probe.

Start the demo if it has stopped. For persistent `Degraded` state, use the controlled stop and start commands. The assigned hostname and Keycloak issuer remain the same. When a verified checkpoint exists, startup checks the archive checksum, restores the synthetic application data into a new isolated PostgreSQL cluster, and creates fresh Keycloak identities and reviewer authorization. Run `start-public-demo.ps1 -Provider ngrok -FreshSynthetic` on a stopped demo to rerun the full synthetic seeding workflow and replace the verified checkpoint after acceptance. The original V79 database stays on its separate local PostgreSQL instance.

To verify the complete restart, capture the verified URL, stop the stack, start it again, and compare the verified URLs:

```powershell
$before = .\infrastructure\deployment\get-public-demo-url.ps1
.\infrastructure\deployment\stop-public-demo.ps1 -WaitSeconds 120
$after = .\infrastructure\deployment\start-public-demo.ps1 -Provider ngrok -WaitSeconds 1200
if ($before -cne $after) { throw 'The verified public URL changed.' }
$after
```

The ngrok Free interstitial may appear before the first page in each visitor’s browser. The visitor can choose **Visit Site** to continue. A browser cookie suppresses the warning on that hostname for seven days. Automated health and signed acceptance checks use ngrok’s client header. The acceptance run also verifies the first-visit flow separately in a clean Edge session. [ngrok browser warning](https://ngrok.com/docs/faq/browser-warning)

When moving the demo to a different checkout, stop it from the previous checkout first. Then start it from the canonical checkout with `-AdoptStoppedController` to reuse the protected controller credential.

The protected controller directory is `%LOCALAPPDATA%\WarehouseOS\public-controller`. It retains the encrypted reviewer credential and launcher logs. Pass `-ReviewerCredentialFile` with the previous run’s `reviewer-password.dpapi` if configuring this controller for the first time. Status reports the provider, configured ngrok hostname, Windows startup task, and the demo health. Read the run’s protected `tunnel.log` for registration failures. The shutdown command signals the owned run and leaves its backups and evidence available. During provisioning it can take until the current step finishes.

### Start automatically after a Windows restart

```powershell
.\infrastructure\deployment\register-public-demo-startup.ps1
```

The task is configured to start the isolated demo when the Windows account that owns the DPAPI profile signs in. It uses that account’s interactive session and limited privileges. Use `register-public-demo-startup.ps1 -Disable` to disable future automatic launches. The ordinary stop command closes the current instance. Keep the laptop online and awake while sharing the demo.

The protected `scheduled-startup.log` in the controller directory records scheduled launcher invocations, ownership and nonzero supervisor exits. If Windows has Task Scheduler Operational history disabled, check the task's last-run information and this log together with the run's protected service logs.

The scheduled launcher records missing or unreadable ngrok profiles before trying to start a service. In manual mode, a start with `-WaitSeconds` rechecks transient public health and issuer failures until its wait window ends.

### Verify a real Windows sign-in

On 19 December 2026 at 12:18 IST the public stack was healthy on the assigned hostname. The last owner logon was 6 December, the last task run was 7 December, and the current manual demo began 12 December. The task state `Ready` means it is waiting. The demo status `Ready` reports public health. Neither establishes automatic startup. [Current evidence](../FINAL_RELEASE_REPORT.md)

1. Record the following baseline from the canonical checkout. Save open work. Use **Start → account → Sign out**, then sign back in as the same owner. Lock, sleep and unlock cannot verify the logon trigger. Leave both the launcher and Task Scheduler controls untouched.

```powershell
Get-Date -Format o
$taskName = 'WarehouseOS Public Demo (ngrok)'
Get-ScheduledTask -TaskPath '\' -TaskName $taskName | Select-Object TaskName, State
Get-ScheduledTaskInfo -TaskPath '\' -TaskName $taskName | Select-Object LastRunTime, LastTaskResult
$ownerSid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
Get-WinEvent -FilterHashtable @{ LogName='System'; ProviderName='Microsoft-Windows-Winlogon'; Id=7001,7002 } -MaxEvents 40 |
    Where-Object { $_.ToXml().Contains($ownerSid) } | Select-Object -First 4 TimeCreated, Id
.\infrastructure\deployment\get-public-demo-status.ps1
```

2. Repeat the read-only checks after returning. Look for a new owner sign-out (7002) followed by sign-in (7001), a matching task launch and a running monitor. Check the logon trigger event in Task Scheduler history where available. Correlate the protected `scheduled-startup.log` invocation and monitored run with a fresh controller run, supervisor PID and start time. A manual recovery must be recorded separately.
3. Allow provisioning to finish. Require one supervisor tree and one owned ngrok agent. The virtual environment launcher and its child Python interpreter share a run ID. Confirm the five loopback listeners on 18880–18884, the verified checkpoint restore and the unchanged ngrok URL. Check PostgreSQL readiness and the public routes from the checkout.

```powershell
& 'C:\Program Files\PostgreSQL\18\bin\pg_isready.exe' -h 127.0.0.1 -p 18884 -U warehouse_runtime -d warehouse_os_test
python infrastructure/deployment/check-public.py https://cilantro-apple-cardinal.ngrok-free.dev --ipv4
```

4. In a clean browser, follow the [reviewer guide](demo-guide.md). Confirm Keycloak sign-in, the isolated database flag, warehouse-scoped grants, item and purchase order reads, denied IAM, cross-scope and write requests, and logout on the same origin. Compare the 19 original V79 table fingerprints read-only against the protected baseline. Record outcomes without copying credentials, tokens or private logs into the release. Keep capability 24 partial if the launch or any required check is unverified.

## Capture synthetic training evidence

The loopback training workflow uses fresh PostgreSQL and Keycloak data, runs signed Edge from receiving to dispatch, saves screenshots and shuts down. It never opens a public tunnel. Stop the owned public demo before training because both reserve the same loopback service ports. Follow up with an ordinary public launch to restore the verified demo checkpoint.

```powershell
. .\infrastructure\deployment\public-demo-common.ps1
$demo = Read-PublicDemoLaunch
$python = Join-Path $demo.artifactsRoot 'phase19/python-security/Scripts/python.exe'
.\infrastructure\deployment\stop-public-demo.ps1 -WaitSeconds 120
try {
    & $python -u .\infrastructure\deployment\windows-demo.py --local-training --schema-version 79 `
        --java 'C:/Program Files/Java/jdk-21/bin/java.exe' --python $python `
        --postgres-bin 'C:/Program Files/PostgreSQL/18/bin' `
        --keycloak (Join-Path $demo.artifactsRoot 'keycloak/keycloak-26.8.2.zip') `
        --caddy (Join-Path $demo.artifactsRoot 'phase20/caddy.exe') `
        --jar $demo.backendJar --dist $demo.frontendDist
    if ($LASTEXITCODE) { throw "Training exited with code $LASTEXITCODE." }
} finally {
    .\infrastructure\deployment\start-public-demo.ps1 -WaitSeconds 660
}
```

Use only reviewed screenshot and catalog metadata from the protected training directory for publication. [Documentation coverage](../DOCUMENTATION_STATUS.md)

### Run a manual scheduler rehearsal

For a separate manual rehearsal only, run the following after stopping the demo. This cannot verify the Windows sign-in trigger. Wait for the status command to report `Ready` before sharing the link.

```powershell
Start-ScheduledTask -TaskName 'WarehouseOS Public Demo (ngrok)' -TaskPath '\'
.\infrastructure\deployment\get-public-demo-status.ps1
```

### Use the Cloudflare fallback

The existing portable Cloudflare tool and temporary Quick Tunnel remain available with `start-public-demo.ps1 -Provider cloudflare`. Each new Quick Tunnel has a different hostname.

### Build artifacts or start a private reviewer demo

1. Build the release JAR with JDK 21 and the Maven Wrapper. Build the frontend with `VITE_WAREHOUSE_OIDC_URL=same-origin`, `VITE_WAREHOUSE_OIDC_REALM=warehouseos` and `VITE_WAREHOUSE_OIDC_CLIENT=warehouseos-web`. Provide a Python environment created from `ai-engine/requirements.lock`, the native PostgreSQL 18 utilities, Playwright and Microsoft Edge.
2. Obtain the official Keycloak 26.8.2 ZIP, Windows Caddy 2.11.7 and cloudflared 2026.12.0 outside the source tree. Verify the Caddy archive against the vendor SHA256 before extracting. The launcher checks the Keycloak archive and tunnel executable against their published SHA256 values. [Keycloak](https://github.com/keycloak/keycloak/releases/tag/26.8.2) · [Caddy](https://github.com/caddyserver/caddy/releases/tag/v2.11.7) · [Cloudflare](https://github.com/cloudflare/cloudflared/releases/tag/2026.12.0)
3. Execute the launcher from the release checkout. Use the verified schema version from the release record. Relative executable arguments are resolved to absolute paths. Keep the terminal running while reviewers are using the URL.

```powershell
python -u infrastructure/deployment/windows-demo.py --java <java.exe> --python <venv-python.exe> `
  --postgres-bin <postgres-bin-directory> --keycloak <official-keycloak.zip> --caddy <caddy.exe> `
  --cloudflared <cloudflared.exe> --jar <release.jar> --dist <production-frontend> --schema-version 79
```

4. Read `public.json` from the run directory after the authenticated reviewer check. It contains the URL, the reviewer username and the synthetic tenant code. The reviewer password is in a separate Windows DPAPI-protected file. Share it through a private password-sharing channel. [Reviewer guide](demo-guide.md)
5. To withdraw the URL, create an empty file named `stop` in that exact run directory or press Ctrl+C in its launcher. The launcher closes the tunnel and its child processes and stops the dedicated PostgreSQL cluster. It keeps the private evidence directory for operational review. Its temporary realm and tokens are bound to that run's issuer. Start a fresh demo and distribute the new link and reviewer credential when the old link expires.

For a deliberately public review account, set `WAREHOUSE_DEMO_PUBLIC_USERNAME` and `WAREHOUSE_DEMO_PUBLIC_PASSWORD` in the launcher process and add `--public-reviewer`. The launcher uses the supplied credentials only for the synthetic warehouse viewer. It verifies denial of writes and access to other warehouses, tenants and IAM administration before publishing the credentials on the landing page. The identity service and migration accounts use independent generated credentials. The public reviewer file is private on disk, is available only through its designated `no-store` route, and is deleted when the launcher stops.

The Windows launcher and the container image install the WarehouseOS Keycloak theme with the same self-hosted Inter font as React. The realm configuration selects the theme and retains Keycloak's inherited login, MFA, and error templates. Existing realms can select the installed `warehouseos` login theme through authorized Keycloak administration. [Keycloak theme documentation](https://www.keycloak.org/ui-customization/themes)

The tunnel exposes only the loopback Caddy origin. Caddy serves frontend assets and client routes, routes the API to Spring, and forwards only the application realm's discovery, login and OIDC endpoints plus Keycloak resources. Keycloak uses the selected public hostname for the issuer, redirect URIs and web origin, with logout returning to the same hostname at `/login`. The public surface denies the Keycloak admin API and master realm, internal AI, configuration files and private management endpoints. PostgreSQL has no tunnel route. Gemini is disabled and the delivery receiver is local and synthetic.

## Linux Compose release

Release `v0.1.1` provides the deployment bundle and digest manifest for the five verified Linux images at schema V79. Use both assets from the same release. All five digests were verified anonymously in GHCR on December 19, and both asset checksums matched GitHub's release metadata. The native Windows ngrok demo follows the Windows instructions above. [Release assets](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/releases/tag/v0.1.1)

The [Compose topology](../infrastructure/deployment/compose.yml) uses PostgreSQL 18.7 with separate application and Keycloak databases. The application has distinct migration, runtime and diagnostics roles. The backend production profile validates JWT signatures with the pinned internal realm's JWKS endpoint and checks the public issuer, expiry and audience. The Python process shares the backend network namespace and listens on loopback. This preserves the existing authenticated transport boundary and timeouts. Caddy is the only service with public ports. Database data and Caddy's TLS state are persistent volumes.

The release manifest includes the patched PostgreSQL runtime image. Use a fresh volume for the Alpine-based database. For an existing Debian-based Compose cluster, retain the original volume and image, take paired logical backups with the original runtime, and restore into a separate Alpine instance. Reconcile collation-sensitive indexes and uniqueness checks, schema version and paired signed access before cutover.

Prerequisites are a supported Linux Docker/Compose host, Python 3, exclusive control of the public hostname, and owner-only secret and backup paths. Set DNS and allow TCP 80/443. Restrict SSH through the host firewall. Use the release bundle and immutable image digest manifest from the same tested release. Start with an empty demonstration installation.

```bash
umask 077
python3 infrastructure/deployment/render-realm.py demo.example.org /private/warehouseos-realm.json
chmod 644 /private/warehouseos-realm.json
install -m 600 infrastructure/deployment/deployment.env.example /private/warehouseos.env
mkdir -m 700 /private/warehouseos-backups
```

Populate the environment file over the administrative channel. Use unique generated values for the PostgreSQL bootstrap, migration, runtime, diagnostics and identity passwords. Use a new random internal AI token between 32 and 180 characters. Keep the host, ACME contact and realm file path consistent. The rendered realm file contains public client configuration only. The realm import is for initialization. Updating redirect URIs in an existing realm requires a controlled Keycloak administration change.

Run the release after an operator approves the target and reviewed versions.

```bash
bash infrastructure/deployment/release.sh /private/warehouseos.env /private/release-images.env \
  /private/warehouseos-backups https://demo.example.org
```

The launcher takes a release lock, verifies pinned images, stops this stack's active writers, archives both databases, verifies that the PostgreSQL archives are readable, records checksums, runs Flyway under the migration identity and waits for services and public checks. Its static migration command requires the expected schema version. Configure an authorized worker only after binding its service identity and approved scopes. Integration references must remain allowlisted through the existing application transport. [Operations runbook](production-operations.md)

Keep an encrypted copy of the backups outside the VM. A restore drill must use a fresh cluster with the same database roles, restore the application and identity archives separately, and verify Flyway history, application relationships and signed reviewer access before cutover. An application rollback uses the previous pinned images only after checking schema compatibility. When a migration is incompatible with the previous application, restore the paired pre-upgrade backups in an isolated instance and reconcile writes after the backup before deciding on a data cutover.

## GitHub verification and delivery

- GitHub hosted jobs start only when the repository variable `WAREHOUSE_CI_ENABLED` is `true`. Before setting it for a private repository, check remaining included usage and configure an Actions budget of $0 with the hard stop enabled. The branch workflow uses standard Ubuntu runners, 35-minute timeouts and no retained image artifacts. [GitHub Actions billing](https://docs.github.com/en/actions/concepts/billing-and-usage) · [Included usage and budget limits](https://docs.github.com/en/billing/reference/product-usage-included)
- [CI](../.github/workflows/ci.yml) covers full Java and Python regression, signed isolated PostgreSQL integration, seeded Flyway upgrade, React production build, signed Edge tests, history secrets and high/critical dependency and image scans. It generates fresh restricted test identities without repository credentials.
- [Release](../.github/workflows/release.yml) accepts a semantic-version tag, repeats the verification gate and publishes digest-pinned images and the deployment bundle only when `WAREHOUSE_PUBLISH_IMAGES` is also enabled. Configure a required reviewer on the release environment where the repository plan supports it. Use a separate deployment approval before invoking the release command on a live host. Preserve private visibility unless the owner approves a change.

## Public acceptance evidence

Record each check with the actual URL, UTC or IST time, commit or build identity, database version and evidence. Use the built-in final status report for current verification outcomes. [Development status](../DEVELOPMENT_STATUS.md)

| ID | Required external verification |
| --- | --- |
| 01–04 | Public HTTPS, signed Keycloak browser session, restricted reviewer permissions, denied cross-tenant and cross-warehouse access |
| 05–09 | Master records, PO and ASN, receiving and putaway, wave release, picking, packing, staging and shipping with inventory invariants |
| 10–11 | Scheduler execution and acknowledged Integrator delivery to the approved synthetic receiver |
| 12–17 | Bounded Copilot tools, read-only Workbench, evidence-linked Support, approval-gated Recovery, advisory predictions and simulator automation |
| 18–22 | Administrator denial, controlled restart, backup and restore, health checks and protection of administrative credentials, service credentials and private listeners |
