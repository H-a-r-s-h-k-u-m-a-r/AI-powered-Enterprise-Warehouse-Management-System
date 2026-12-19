# WarehouseOS Development Status

**Last checked:** 2026-12-19, IST

**Checkout:** `codex/consolidated-release` in the original WarehouseOS workspace. The accepted Phase 19 and Phase 20 refs, the Java upgrade branch, and the local stash retain their original history.

Phase 18 Warehouse Automation Gateway passed local simulator acceptance at `554f6b1`. Phase 19 passed local acceptance at isolated migration V79 on 2026-12-06 IST. Verified coverage is **23 of 24 capabilities (95.83%)**.

### Phase 20 public acceptance, 19 December 2026 IST

Checked the running native installation from `030786f` on the [assigned ngrok Free hostname](https://cilantro-apple-cardinal.ngrok-free.dev). No hosting or configuration change was required. The release report, README, Windows deployment procedure, UAT-020 evidence, capability ledger and submission ZIP were updated. Application modules, frontend integration, V79 schema, API inventory, local AI settings and access controls are unchanged.

| Verification | Command or evidence | Outcome |
| --- | --- | --- |
| Windows session | `Get-WinEvent` (System Winlogon 7002/7001), `Get-ScheduledTask`, `Get-ScheduledTaskInfo`, protected controller log | At 12:18 IST the owner last signed in on 6 December at 10:42:24. The task last ran on 7 December at 17:19:59. It is enabled for the correct account and checkout, limited, interactive and set to ignore duplicate starts. Scheduler Operational history was disabled and no scheduled startup log was present. No new sign-out/sign-in or unattended launch was observed. |
| Ownership and connectivity | `get-public-demo-status.ps1`, `Get-CimInstance Win32_Process`, `Get-NetTCPConnection`, `pg_isready.exe` on 18884 and `Get-FileHash` | Ready. One supervisor tree launched manually on 12 December, one owned ngrok agent and five loopback listeners. The agent and synthetic checkpoint checksums matched. PostgreSQL accepted connections, Flyway reported V79 and anonymous local AI health returned 401. |
| Public edge | `python infrastructure/deployment/check-public.py https://cilantro-apple-cardinal.ngrok-free.dev --ipv4` | Landing, HSTS, Spring health, exact Keycloak issuer, OIDC endpoints and signing keys passed. Anonymous identity returned 401 and all six private route probes returned 404. |
| Production frontend | `npm.cmd --prefix frontend run build -- --outDir <isolated-output>` with same-origin OIDC | TypeScript and Vite passed. All 14 output files matched the active deployment by SHA-256. |
| Reviewer | `node.exe --input-type=module` with an in-memory Playwright Edge check using the existing reviewer and verified synthetic checkpoint | Passed the clean ngrok first visit, Keycloak PKCE login, isolated database assertion, all 19 scoped grants, item and purchase order reads, hidden creation controls and same-origin logout. IAM, other warehouse, other tenant and item creation each returned 403. The first test used numeric IDs. The retry matched the API's string IDs. |
| Development preservation | `psql.exe -X -w -qAt` on 55432 with read-only transactions and the protected fingerprint query | After using the local DPAPI reader, both before and after reviewer testing the original database reported V79, no failed migrations and 19/19 matching table fingerprints against 12 December. No development writes or migration commands ran. |
| Submission | `docs.submission.verify.build_package()`, ZIP integrity and source comparison, local Markdown link checks, `gitleaks dir --max-archive-depth 1`, `gitleaks git --staged`, `git diff --cached --check` | Same 109 allowlisted files including 35 PDFs. Only four packaged Markdown files changed. ZIP SHA-256 `23e4d717a66fea8ebe178a5772021179394e472b37d1d83d2e040db3fda25b25`. Link, redacted secret and whitespace checks passed. |

**Open check.** The owner must complete a genuine [Windows sign-out and sign-in](docs/deployment.md#verify-a-real-windows-sign-in). Correlate the new session with Task Scheduler, scheduled launcher evidence and a fresh supervisor, then repeat the external and preservation checks. No manual launch or simulated trigger was used. Full Java, Python, signed workflow and image suites were not repeated locally for this documentation update. The hosted CI and release runs for `85465fd` were reconfirmed successful on GitHub. The ledger counts 23 completed groups and one partial group, so completion remains 23 ÷ 24 = **95.83%**.

### December 18–19 container and CI verification

Hosted CI on `main` confirmed the workflow #7 remediation and surfaced two newly reported HIGH findings in Caddy's `golang.org/x/net` v0.62.0. Revision `85465fd` pins v0.64.0, while retaining Go 1.27.5. Both hosted jobs passed. `bash infrastructure/ci/verify.sh` verified signed PostgreSQL integration, 101 Java tests with zero skips, the seeded V2–V79 upgrade and nine authenticated Edge tests. Python dependency validation, 133 Python tests and the frontend production build also passed. `bash infrastructure/ci/containers.sh` rebuilt all five images, verified public and private Caddy routes, exchanged a Keycloak authorization code using HTTPS PKCE, accepted the signed JWT in Spring and denied IAM administration to the unprivileged account. Repository secret and dependency scans passed. Trivy found zero HIGH or CRITICAL findings across all five images. [Passing main run](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/50309294147) · [Advisory review](docs/container-security.md)

The `v0.1.1` gated workflow initially passed both verification jobs and the exact-image rebuild and scan. GHCR then returned `unknown blob` on the edge image push after accepting the backend and AI uploads. The first attempt stopped before creating a release bundle. [Release attempt 1](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/50309302049/attempts/1)

The failed publication job was rerun on December 19 with the same tagged source and all existing checks. It rebuilt and rescanned all five images and successfully published the release. Both downloaded release assets matched GitHub's SHA-256 metadata, and anonymous GHCR requests matched all five manifest digests. The manifest requires V79. The temporary publish authorization was restored to its prior absent state. The public ngrok health endpoint returned HTTP 200. A read-only check matched all 19 original V79 database fingerprints on December 18. The documentation library and submission ZIP match the accepted submission commit. No migration was applied to development and no paid runner or infrastructure was used. [Successful publication job](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/50309302049/job/155675556103) · [Public release](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/releases/tag/v0.1.1)

### December 12 container security follow-up

Hosted workflow #7 failed at Trivy with one HIGH finding in Caddy and five in the Keycloak image. Susceptible Go JOSE v3 dependencies were replaced with the upstream v4 migration. The optimized Keycloak 26.8.2 distribution now uses pinned Alpine and Temurin 21.0.13.1+2 with a checksum-verified Guava 33.7.2-jre update. Both Maven dependency downloads use a pinned checksum before use in the Linux images. Containment and review of the six advisories are recorded in the security report. [Container security review](docs/container-security.md)

Both jobs passed for `d1cd08f`. Isolated CI verified 101 Java, 133 Python and nine authenticated Edge tests, a seeded V2–V79 PostgreSQL upgrade, five container builds and zero HIGH or CRITICAL image findings. The Compose stack also authenticated a temporary Keycloak user through Caddy using HTTPS PKCE. It accepted the signed JWT at Spring and denied the administrative endpoint. Local syntax checks used `bash -n infrastructure/ci/containers.sh`, `python -m py_compile infrastructure/ci/check-container-auth.py` and `git diff --check`. The active Windows demo was verified on its original HTTPS hostname. The original V79 database matched all 19 protected fingerprints and the archived submission kept its verified checksum. The Windows sign-in acceptance item remains open. [Hosted verification](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/48972208695)

The same revision was fast-forwarded to `main` and released as `v0.1.0`. The tagged workflow passed regression, image verification and the exact-image rebuild and scan before publishing all five OCI images. The public GitHub release manifest specifies V79 and the five verified registry digests. The temporary publication variable was restored to its prior absent state. [Tagged release](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/releases/tag/v0.1.0) · [Publication job](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/48972732729)

The first run on `main` hit a Maven distribution download failure in regression and an occupied host port 443 in the Compose smoke test. The follow-up makes regression and the backend image use the same checksum-verified Linux Maven installer. Caddy and Keycloak probes now run over the isolated Docker network. Both jobs passed for `abcca49` on the validation branch. On December 18, a read-only check matched all 19 original V79 database fingerprints. The ngrok endpoint returned HTTP 200 and the submission archive matched its published SHA-256. All five GHCR digests were also verified through anonymous manifest requests. [Initial run on main](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/48972728903) · [Follow-up validation](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/48973708583)

### December 12 public recovery and hosted verification

The Windows task was still monitoring the December 7 demo. Task Scheduler's Operational history was disabled. The protected ngrok logs showed heartbeat timeouts with DNS and reconnect errors on December 12. The existing app and proxy listeners were present, and their local HTTP probes timed out during the outage. The owned stack was restarted and the accepted synthetic application checkpoint was restored into a separate isolated PostgreSQL cluster at V79. The new Keycloak realm reissued the synthetic identities and the reviewer grant was reprovisioned under the signed operator.

The recovered public demo reported `Ready` on the same HTTPS hostname, with all five loopback listeners. Signed Edge verified the `GFG_user` login, administration and scope denials, logout, and light landing. Concurrent PowerShell start calls reused the same supervisor and single ngrok agent. A read-only check found zero mismatches across all 19 fingerprints for the original V79 database. Startup now backs off between up to three tunnel registrations and logs protected evidence by attempt. The active supervisor allows native reconnection and can replace only its owned agent after continued public health failures. A Windows logoff and fresh sign-in remains a coordinated check.

Git Credential Manager authenticated the configured repository. Its original empty `main` was initialized with the scanned release and the repository was made public with the owner's approval. Hosted CI uses standard `ubuntu-24.04` runners. The second run passed the PostgreSQL and signed Keycloak regression, seeded migration to V79, 101 Java tests with no skips, 133 Python tests and nine Edge tests. Its repository secret and dependency scans passed. Its patched Alpine Java image passed the image scan. The next image scan reported 85 high and two critical findings in the Python image's Debian base, which prevented release publication. [Hosted CI run](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/48932020439)

Operational training includes 18 manuals and an index with 18 companion links. The new isolated training run captured a planned shipment, executed Workbench query results and a populated synthetic forecast. The signed scenario passed in 1.4 minutes. The submission adds 13 technical PDFs, a final project report, catalog-backed diagrams, an editable presentation and the demo guides. The PDF library is separate from capability 24. [Documentation evidence](DOCUMENTATION_STATUS.md) · [Submission index](output/SUBMISSION_INDEX.md)

The next hosted run passed regression, built all five images and passed Compose health, Flyway and HTTPS smoke. Trivy passed the patched Java backend and the Alpine Python runtime. It still found nine high findings in the Caddy binary, seven high operating-system findings and one high Guava finding in the Keycloak image, and 25 high and one critical Go findings in PostgreSQL's bundled `gosu`. The approved publication gate denied those artifacts. The release candidate moves Caddy to the current stable 2.11.9 image and rebuilds `gosu` 1.20 with pinned Go 1.27.5. The current supported Keycloak release remains 26.8.2, which contains the flagged Guava version. No scanner exception has been added. [Hosted image evidence](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/48934130808)

The `29c2d1d` candidate built and passed Compose smoke again. Trivy reported zero high or critical findings in the backend, AI engine and PostgreSQL images. The Caddy 2.11.9 binary still has three high dependency findings. Keycloak 26.8.2 still has eight high findings across its operating system and Guava. The strict scan held registry publication. The hosted regression passed after retrying a failed Maven download. The owned Windows demo is ready on its assigned URL after a manual restart with one agent and fresh signed reviewer evidence. A new Windows sign-in was not observed during the coordinated test. [Latest hosted verification](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/48935412317)

The `5737d36` candidate passed the hosted regression with 101 Java, 133 Python and nine signed Edge tests and a seeded V2–V79 upgrade. The first image job failed before scanning on a transient Maven download. Its rerun built five images, passed Compose smoke and reduced the count to six HIGH and zero CRITICAL findings. The proxy rebuild corrected the compression and HTML parser findings. The official Keycloak refresh cleared the three SQLite findings. The remaining go-jose, glibc, OpenJDK and Guava findings still block registry delivery. [Hosted CI](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/48941581759) · [Security review](docs/container-security.md)

The December 12 final public recovery restored the same ngrok URL, with one agent and all five loopback application listeners. A fresh external Edge session passed reviewer login, warehouse reads, scope denials and logout. All 19 original V79 fingerprints matched after the independent training run and manual restore. No new Task Scheduler timestamp or scheduled startup log appeared after the sign-in baseline. The task remains enabled and automatic sign-in acceptance remains open. No Flyway migration, application API or capability-ledger change accompanied the documentation work. [Final release report](FINAL_RELEASE_REPORT.md)

On the published application revision `c9fa1a4`, hosted regression again passed 101 Java, 133 Python and nine signed Edge tests, including seeded PostgreSQL V2–V79 verification. The image job scanned 42 commits with zero Gitleaks findings, built all five images and passed Compose readiness. Its Trivy scan reproduced six HIGH findings and zero CRITICAL findings. The follow-up submission changes affect documents, diagrams and the archive. The external public endpoint, documentation link and 19 original V79 fingerprints were verified. Capability 24 remains partial. [Published CI run](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/48964595541) · [Submission package](output/WarehouseOS_Hackathon_Submission.zip)

### ngrok static public demo

On 2026-12-07 IST, the Windows demo launcher gained support for a free account-assigned ngrok HTTPS hostname. The portable ngrok 3.39.13 executable passed Windows Authenticode verification. The protected profile keeps the authtoken in Windows DPAPI, and the launcher gives it only to the ngrok process environment. The ngrok inspector and remote agent management are disabled. Only the loopback Caddy origin is forwarded. The existing isolated database, Keycloak realm and reviewer provisioning paths remain separate from the original V79 development database.

`ngrok config check`, Python compilation, Node syntax and origin checks, PowerShell parsing, Keycloak realm rendering, and the React production build passed. Local DPAPI storage and rotation checks passed. The signed Edge receiving-to-dispatch test passed in 3.2 minutes over the assigned HTTPS origin. It exercised the synthetic warehouse, Console, Integrator, Copilot, read-only SQL Workbench, Support, approval-gated Recovery, advisory predictions, and the automation simulator. Both isolated PostgreSQL archives restored and reconciled. `GFG_user` signed in before and after the internal service restart, read the assigned synthetic warehouse, and was denied item writes, IAM administration, and cross-warehouse and cross-tenant reads. Keycloak logout returned to the same public origin. The redesigned landing displayed the verified reviewer account and stayed light with a dark browser preference. A separate clean Edge session saw ngrok's first-visit warning with ordinary browser headers, chose **Visit Site**, and reached WarehouseOS.

The full `stop-public-demo.ps1 -WaitSeconds 120` shutdown closed all demo loopback ports and the owned tunnel. The stale Microsoft Store ngrok process had no connections or demo ownership and was stopped separately. `Start-ScheduledTask -TaskName 'WarehouseOS Public Demo (ngrok)'` launched the fresh isolated stack in the current Windows session at 17:19:59 IST. The enabled sign-in trigger uses the current account with interactive, limited privileges. The successful task run finished provisioning at about 17:36 IST, and `get-public-demo-status.ps1` reported `Ready` with one owned ngrok agent. `get-public-demo-url.ps1` returned the same assigned HTTPS origin before shutdown and after startup. A fresh Windows sign-in was outside this test.

The scheduled run passed the signed Edge receiving-to-dispatch test in 7.3 minutes. The existing read-only investigation retry recovered one `ENGINE_TIMEOUT` within the test. The application and identity archives were restored and reconciled, and a fresh `GFG_user` session passed after that internal service restart, including Keycloak logout and the reviewer scope denials. The verified light-theme landing displayed the reviewer account. `python infrastructure/deployment/check-public.py <origin> --ipv4` reconfirmed the exact Keycloak issuer and RSA signing keys, HTTP 401 for the anonymous API request and HTTP 404 for all six private routes. All five demo listeners were present. PostgreSQL accepted loopback connections, and the FastAPI loopback health route required a service credential. Gemini remains disabled for the public demo.

Earlier scheduled attempts encountered a login timeout and connection resets. The launcher records one readiness sweep per attempt, uses IPv4 for ngrok verification on this host, and permits bounded retries for transient connections during read-only browser navigation. The status probe passed under Windows PowerShell 5.1 and PowerShell 7. The original development proxy and backend returned `UP`. The V79 database matched all 19 protected table fingerprints before and after full demo shutdown and restart. A scan of 112 deployment logs found no ngrok token, reviewer password or JWT matches. Python compilation, Node syntax and origin checks, PowerShell parsing, workflow lint and the staged Gitleaks scan passed. [Public demo](https://cilantro-apple-cardinal.ngrok-free.dev) · [ngrok setup and verification](docs/deployment.md#set-up-the-ngrok-free-domain)

### Original project consolidation

On 2026-12-07 IST, the original checkout moved to a canonical copy of the accepted release tree at `9be610c`, including the enterprise UI and both packaging UAT fixes. The Java upgrade branch had no unique commits. The existing stash and the untracked consolidated UAT report were retained locally. The publication ancestry uses a project-only commit identity and initially matched the accepted Git tree byte for byte. The original Git ancestry remains available locally. The release history was scanned with Gitleaks and checked for the private UAT markers before publishing.

PostgreSQL 18 on port 55432 retained the original `warehouse_os` database. A V70 custom archive was checksummed, inspected and restored to a separately named database. Flyway applied V71 through V79 there first. After a final backup with the old backend stopped, the same migrations ran in place under the migration identity. All 19 protected table fingerprints matched across backup, restore, rehearsal and cutover. The retained records included the original tenant and warehouse, item and supplier, purchase order and line, and scoped permissions. The source had zero ASN headers or lines before the upgrade. The archive and fingerprints are in the operator's protected local state.

The original React app serves on 5173, Spring Boot on 8082, existing Keycloak on 8180, and FastAPI on 8093. The original database is now V79, and the backend launcher has Flyway disabled. A new shared loopback credential connects Spring and FastAPI. The existing Keycloak realm serves the branded login and PKCE. The configured sandbox credential can read metadata for `gemini-3.1-flash-lite`. The isolated reviewer environment remains separate from the original data and realm.

The development account's existing platform administrator binding was verified against the live Keycloak subject and the upgraded database. The original frontend proxy returned HTTP 200 for health and HTTP 401 for anonymous identity requests. The original and rebuilt backend artifacts match across all 711 runtime entries after normalizing line endings in SQL and text configuration. The owner’s interactive sign-in is separate from the verified signed test identities. Live content generation was outside this run’s Gemini metadata check.

Full verification passed on 2026-12-07 IST. `mvnw.cmd verify` passed 101 tests with zero failures, errors, or skips, including the seeded PostgreSQL migration test. `python -m pip check` passed. `python -m pytest -q` passed 133 tests with one existing AnyIO deprecation warning. Both `npm.cmd run build` variants passed. Signed `npm.cmd run test:e2e -- --timeout=240000` passed nine Edge cases in 2.6 minutes, including both UOM packaging fixes and the full warehouse workflow with the AI, Console and Integrator checks. Compose configuration, Caddy validation, Bash syntax, and `actionlint` passed. Verification workers stopped before fixture cleanup, which confirmed zero matching tenants in the regression database. The disposable restored copy was removed after acceptance and both V70 backups were retained.

The public supervisor moved to the original checkout with the canonical artifacts. The signed public warehouse workflow passed in 3.3 minutes on Cloudflare before the ngrok cutover. The demo restored and reconciled both synthetic database archives. After restarting the isolated services, the HTTPS checks, signed `GFG_user` session, warehouse and tenant restrictions, and light-themed landing all passed. The original development stack remained healthy.

`npm audit` reported zero advisories. A separate check of 41 deployment and verification logs found no configured credential or JWT matches. The remote is configured. Git Credential Manager awaits the owner’s browser authorization, so GitHub publishing, remote `main` reconciliation, and hosted CI remain pending. Local `main` points to the consolidated release, and the old local `main` is retained as `codex/pre-consolidation-main`. Verified coverage remains **23 of 24 capabilities (95.83%)**. [Target GitHub repository](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System)

### Public demo restoration

On 2026-12-07 IST, the previous Quick Tunnel hostname returned NXDOMAIN and the running connector logged `Unauthorized: Tunnel not found`. The local demo services were still listening. The old supervisor honored its shutdown marker. The PowerShell launcher started a separate V79 PostgreSQL cluster, generated a new HTTPS origin and rendered matching Keycloak issuer, redirect and web-origin settings. Caddy served the existing same-origin React build and forwarded to the isolated backend and application realm. The disposable `GFG_user` credentials were reused through Windows DPAPI for a new reviewer identity in the synthetic realm. Development and UAT remained at V70 at that checkpoint. The tunnel was retired during original project consolidation.

The signed Edge receiving-to-dispatch workflow passed in 4.9 minutes. The first attempt reached the support workflow and hit HTTP 401 on a fixture call using the token captured at sign-in. The verified rerun followed the browser's refreshed authorization. Keycloak retained its five-minute access token lifetime. The reviewer signed in and could read the assigned synthetic warehouse’s item and purchase orders. IAM, cross-tenant and cross-warehouse reads and item writes were denied. Both database archives were restored into isolated databases and reconciled. The public HTTPS, scope and signed reviewer checks passed again after PostgreSQL, Keycloak, Spring Boot, FastAPI and Caddy restarted.

`python infrastructure/deployment/check-public.py <origin>` confirmed the HTTPS landing, Spring health, exact OIDC issuer and JWKS, HTTP 401 for anonymous API access and HTTP 404 for administration, the master realm, internal AI and private management routes. PostgreSQL accepted loopback connections on 18884. The Python internal health route required service authorization on loopback. The delivered React HTML matched the verified redesign artifact. Edge verified the light landing with a dark device preference and confirmed that the displayed account matched the signed reviewer. The dedicated reviewer route returned `Cache-Control: no-store`. A scan of 44 deployment and controller logs found no reviewer password or JWT matches. The Java application, React production assets and migrations used the existing release build.

PowerShell verification covered detached launch, repeated start with the same running supervisor, two safe port-conflict attempts, rejection of a stopped supervisor’s URL, and script parsing under Windows PowerShell 5.1 and PowerShell 7. The documented start command returned the verified URL, and the status command reported `Ready` with all five loopback listeners and public HTTPS. The Windows controls preserve the protected DPAPI reviewer file between launches. The Quick Tunnel hostname can rotate and requires the laptop to remain online. Capability 24 remains partial. [Windows restart commands](docs/deployment.md#restart-the-public-reviewer-demo-on-this-laptop)

### Enterprise UI refresh

The release checkout adds a light, blue-accented Inter workspace and public landing, a responsive permission-aware navigation sidebar, and a matching inherited Keycloak login theme. The warehouse overview uses existing scoped APIs for counts. The redesign covers the shared controls in warehouse administration, Console, Integrator, RF Terminal, Automation and the AI workspaces. It adds no Flyway migrations or backend API changes. Design references include role-based navigation and object pages, role-aware warehouse workflows, and responsive model-driven forms. [SAP Fiori](https://www.sap.com/design-system/fiori-design-web/v1-145/discover/sap-products/sap-s4hana-only/best-practices-for-designing-sap-fiori-apps) · [Blue Yonder WMS](https://blueyonder.com/resources/blue-yonder-ai-powered-wms-unified-faq) · [Microsoft model-driven forms](https://learn.microsoft.com/en-us/power-apps/maker/model-driven-apps/design-considerations-main-forms)

Verification on 2026-12-07 IST passed both React production builds, Compose validation and Caddy adaptation. The authenticated Edge suite passed all nine scenarios in 2.4 minutes using signed Keycloak identities and PostgreSQL. It covered desktop and mobile navigation, the landing page, the themed login, scoped overview counts, existing warehouse and AI workflows, and reviewer restrictions. An earlier visual assertion found that inherited Keycloak padding narrowed the desktop login card to 236 px. The corrected card measured 432 px and passed the rerun. The isolated regression database was reconciled at V79 with zero matching test fixtures. The development database and UAT records stayed at V70. [Reviewer guide](docs/demo-guide.md)

The initial redesigned public demo passed the signed receiving-to-dispatch browser workflow in 3.7 minutes. Both isolated databases were restored and reconciled. Public HTTPS and a fresh signed reviewer session passed after PostgreSQL, Keycloak, Spring, FastAPI and Caddy restarted. The reviewer was denied item writes, IAM administration, and other warehouse and tenant records. The landing page showed the disposable `GFG_user` account after those checks. The public browser also verified that the site stays light when the browser prefers dark mode. [Reviewer guide](docs/demo-guide.md)

### Phase 20 CI/CD and deployment

| Checkpoint | Status | Evidence |
| --- | --- | --- |
| 20A Repository and UAT | Verified locally | The release branch keeps the accepted Phase 19 ancestry. Main and the Java upgrade workflow shared commit `861d8bf`. The existing stash and original UAT report remain in their original checkout. Reviewed all 17 findings. The PostgreSQL and signed Edge tests passed for EA = 1, CS = 20, PLT = 500, conversion labels, invalid mappings and the packaging quality result. [UAT backlog](docs/uat-backlog.md) |
| 20B Container and production configuration | Hosted image verification passed | All five Linux images built on the hosted runner and passed the strict Trivy gate. The isolated Compose stack verified Caddy HTTPS routes and Keycloak sign-in. The one-shot Spring migration command uses a separate credential and refuses a schema version different from the release manifest. |
| 20C Continuous integration | Hosted CI passed | `actionlint` and Bash syntax validation passed. The public repository uses standard GitHub-hosted runners. `main` passed both jobs, including secret and dependency scans, the V2–V79 upgrade and authenticated Edge checks. |
| 20D Hosting | Free tunnel verified | The assigned ngrok hostname serves the canonical Windows demo through an isolated loopback reverse proxy. The laptop must remain online. Cloudflare Quick Tunnel is available as a temporary fallback. [Deployment guide](docs/deployment.md) |
| 20E–20G Release, reviewer and public verification | Registry and public demo verified, Windows sign-in open | The gated workflow published all five Linux images. An explicitly triggered scheduled restart retained the assigned HTTPS hostname. The signed Edge business run passed in 7.3 minutes and seeded the isolated synthetic warehouse. Restricted reviewer verification, logout, health checks and both database restores passed. Automatic launch from a fresh Windows sign-in remains to be verified. |
| 20H Documentation | Local submission package verified | The current URL, reviewer instructions, architecture, screenshots, test evidence and UAT backlog are in the release checkout. [Deployment guide](docs/deployment.md) · [Reviewer guide](docs/demo-guide.md) |

Local Phase 20 regression on 2026-12-06 IST recorded 101 passing Java tests with no failures or skips in `mvnw.cmd verify`, including the seeded V2–V79 PostgreSQL upgrade. The expanded packaging method passed separately against signed PostgreSQL. Python `pip check` passed and `python -m pytest -q` reported 133 passing tests with one existing AnyIO deprecation warning. The rebuilt React application passed `npm.cmd run build` and all 8 authenticated Edge scenarios in 2.7 minutes with `npm.cmd run test:e2e -- --timeout=240000`. An earlier attempt used a stale frontend bundle. The next attempt retained an assertion for the old single-tier dimension finding. The final run checked the actual combined CASE and PALLET finding and passed.

The development listeners were observed on Oracle 8080, Spring 8082, Vite 5173, Keycloak 8180 and PostgreSQL 55432. PostgreSQL reconciled development V70 and isolated verification V79 and confirmed zero leftover scoped fixtures in the shared test database. Phase 20 does not add a migration. The temporary demo cluster separately migrated to V79.

Security verification on 2026-12-06 IST found zero Gitleaks findings in the 29-commit Phase 19 ancestry and the staged release changes after moving a published checksum out of a source assignment. npm audit reported zero vulnerabilities across the lock, and OSV reported zero matches for 49 Python and 92 Maven packages. A scan of the staged diff and 565 verification logs and reports found zero matches for nine configured credential values and signed bearer tokens. Container image and hosted CI scans await a runner.

#### Public acceptance on 2026-12-06 IST

The external Edge business scenario and reviewer sessions used the original public HTTPS tunnel, the isolated V79 database and real Keycloak signatures. The shared development database stayed at V70. The original tunnel was retired for the UI refresh.

| ID | Verified public demo result |
| --- | --- |
| 01 | HTTPS loaded the WarehouseOS frontend and returned the expected HSTS header. |
| 02 | Keycloak discovery advertised the exact HTTPS issuer and published an RSA signing key. Signed Edge sessions loaded the application. |
| 03 | The reviewer received warehouse-scoped permissions and viewed the synthetic master and inbound records. |
| 04 | The reviewer request was denied for both a separate tenant and a separate warehouse. |
| 05 | The Item Master loaded the synthetic SKU and its EA base unit. |
| 06 | Signed requests created and read purchase order and ASN records, including the sample inbound shipment. |
| 07 | Receiving and putaway preserved the expected inventory balances and stock movement history. |
| 08 | Wave preview and release produced allocation and reservation evidence. |
| 09 | Reservation-backed picking, packing, staging, shipment and dispatch reconciled physical stock. |
| 10 | A durable Console job materialized and processed shipment event delivery. |
| 11 | Integrator recorded the controlled loopback receiver's event acknowledgement. |
| 12 | Copilot executed bounded registered tools against scoped application evidence using local rules. |
| 13 | SQL Workbench supported scoped read-only queries and rejected the tested unsafe statement path. |
| 14 | Support investigation linked to real synthetic warehouse evidence. |
| 15 | Recovery exercised proposal and approval controls without unattended recovery. |
| 16 | Predictive analytics returned advisory evidence from synthetic fixtures. |
| 17 | Automation exercised explicitly labeled simulator actions. |
| 18 | The signed reviewer received HTTP 403 for IAM permissions. Public Keycloak administration returned HTTP 404. |
| 19 | The scheduler drained and the isolated application services and PostgreSQL restarted. Public health and a fresh signed reviewer session passed afterward. |
| 20 | PostgreSQL restored and reconciled both disposable copies. The application archive was 1,863,947 bytes and the identity archive was 266,374 bytes. |
| 21 | The public health route, Keycloak discovery and the authenticated internal AI readiness check passed. |
| 22 | Private management, configuration and internal AI routes returned HTTP 404. PostgreSQL bound to loopback, and the reviewer secret stayed in Windows DPAPI storage. |

Two earlier rehearsal services are stopped. The automatic approval review blocked recursive removal of their protected local data directories. Those directories remain outside Git. The final demonstration is running from a separate directory.

### Phase 19 local acceptance

The three-part brief contains all 19 sections, including the restored synthetic-demo requirements. Work on Part B started from Phase 18 commit `554f6b1`. The development stack was already running on backend port 8082 with another listener on 8080. Migration and workload verification use isolated PostgreSQL and separately built application artifacts.

| Checkpoint | Status | Evidence |
| --- | --- | --- |
| 19A Effective configuration and active policy protection | Verified locally | Signed PostgreSQL tests passed for system, tenant, company, warehouse, zone and process settings, effective precedence, inheritance, stale and unauthorized writes, retention pinning and active workflow safety. V79 completes staged versioning across the policy families listed in the brief. |
| 19A Shipping and outbound policy drafts | Verified for two families | On 2026-12-06 IST, signed PostgreSQL tests verified draft creation, validation, explicit activation, retirement, stale base rejection, permission enforcement and exactly one publication from two concurrent activations. The receiving-to-dispatch test rejected activation during an active load and published the same validated draft after dispatch. |
| 19A Receiving and inventory policy drafts | Verified locally | On 2026-12-06 IST, four focused Java tests and a subsequent 97-test Java regression passed. Active receipts stayed on their pinned receiving revision and a pending adjustment still required independent approval after the inventory policy changed. Administration exposes the draft workflow for receiving, inventory, outbound and shipping. The Edge scenario verified that workflow through the shipping editor. |
| 19A Allocation and wave release policy drafts | Verified locally | On 2026-12-06 IST, three signed V78 Java tests passed, including the seeded upgrade. A planned wave prevented policy draft activation for both of its policy codes. An unrelated code could activate and the same two drafts activated after release while the original wave retained its revisions and stock. The authenticated Console scenario verified that the allocation editor loaded and preserved the zone mapping while publishing a changed priority. |
| 19A Putaway, picking location and automation drafts | Verified locally | On 2026-12-06 IST, four focused V79 Java tests passed with signed Keycloak identities. The tests covered seeded migration, active assignments and wave plans, controller connection and scope, publication and retirement. The authenticated Console scenario passed in 33.7 seconds, including publishing each remaining policy family. |
| 19B Local launcher and provisioning | Verified locally | The launcher continued to support the verified 8082 development setup with Oracle on 8080. On V79 the isolated backend, frontend and AI engine passed signed readiness and managed shutdown. The signed V79 demo was created and removed in the isolated database. The authorized development account binding remains separate from the isolated sign-in exercise. |
| 19B Optional AI launcher | Verified locally | On 2026-12-06 IST, `start-warehouseos.ps1 -TestDatabase -Ai` reached authenticated Python readiness on 18083, Spring Boot readiness on 18082 and frontend proxy readiness on 5174. The launcher now uses a hexadecimal internal bearer that matches the Python contract. `stop-warehouseos.ps1` stopped all three managed services. PostgreSQL and Keycloak were reused. |
| 19B IAM role lookup | Verified in a focused run | On 2026-12-06 IST, six signed Java tests and one focused Edge test passed. The grant picker found Warehouse Viewer by code, preserved tenant and warehouse restrictions, revoked the grant and cleaned its fixtures. |
| 19C Python advisory remediation | Verified on the patched lock | On 2026-12-06 IST, installed Starlette 1.3.1, LangGraph SDK 0.4.14 and pytest 9.0.3 matched the lock. OSV returned zero matches for all 49 pins. `pip check` and 133 Python tests passed. [Advisories and verified versions](docs/production-operations.md#dependency-findings) |
| 19C Security review | Partially verified | On 2026-11-29 IST, signed live Keycloak checks confirmed authorization for the instance API, denial to a viewer and no cross-origin grant. The npm production audit found zero known advisories. OSV found zero matches across 91 identified Maven libraries and advisories in three of 49 pinned Python dependencies. One embedded Maven artifact was unmapped. See the [security findings](docs/production-operations.md#dependency-findings). |
| 19D and 19E Database health and observability | Partially verified | V71 added a global instance diagnostics grant. The seeded V2–V72 upgrade and bounded aggregate reads passed. A first combined metrics query timed out, so database size is sampled independently. The scheduler baseline used the existing queue index across 12,000 synthetic executions. V72 narrowed the template after reproducing a statement timeout. All 31 Workbench templates and the real replenishment workflow passed in the focused run with the original deadlines. The broader intermittent timeout remains under investigation. |
| 19E HTTP aggregate completeness | Verified locally | Two signed V77 Java tests passed. With Spring's route timer capped at four URI tags, the process timer counted all eight intervening requests and one HTTP error. Instance diagnostics kept the global permission check and correlation ID. |
| 19E Mixed workflow benchmark | Verified locally | On 2026-12-06 IST, three sequential authenticated Edge runs completed 907 sampled operations at 5.14 per second with zero errors. All 36 reservation cycles, stock conservation checks, shipments and delivery acknowledgements passed. [Benchmark results](docs/production-operations.md#mixed-receiving-to-dispatch-workload) |
| 19D Workbench reliability follow-up | Verified for the narrowed read | The V73 full run returned `STATEMENT_TIMEOUT` for `MISSING_PICK_TASK`. V74 isolates the committed-allocation check in a scoped diagnostic view and retargets the Workbench and Support reads. All 31 templates passed in the subsequent full run under the unchanged 2,500 ms statement and 200 ms lock deadlines. |
| 19F Backup and restore | Verified locally | The V79 drill backed up 12,111,388 bytes in 5,172 ms and restored them in 15,749 ms. Scope, catalog, the synthetic scheduler result, Flyway history and the selected B-tree check passed. Both disposable databases and the archive were removed. |
| Part B retention preview | Verified locally | Authorized preview found the seeded 120-day fixture at a 90-day cutoff and excluded it at 150 days. An out-of-range cutoff and a viewer were rejected. The source row remained present and the archive remained empty. |
| Part B operations and governance | Verified locally | The signed regression exercised a maintenance window, in-flight worker draining, evidence-based alerts, retention preview, instance diagnostics and read-only Copilot evidence with authorization checks. The runbook records recovery, retention and export procedures and deployment limitations. [Production operations](docs/production-operations.md) |
| 19G and 19H Administration and acceptance | Verified locally | V79 passed the frontend build, all 101 Java tests, all 133 Python tests and all eight authenticated Edge scenarios. The browser checked native policy drafts, effective configuration, maintenance, health and Copilot navigation. It kept scoped access boundaries and existing receiving-to-dispatch workflows. |

Part B regression used Java 21, PostgreSQL 18.4 and live Keycloak. On 2026-11-29 IST, `mvnw.cmd verify` from an isolated source copy packaged the backend and passed 91 tests with zero failures or skips. This included signed concurrent inventory reservations and idempotent shipment confirmation. `python -m pytest -q` passed 121 tests, `python -m pip check` passed, and `npm.cmd run build` wrote the production frontend to an ignored directory.

On 2026-11-30 IST, `npm.cmd run test:e2e -- --timeout=240000` passed all eight authenticated Edge scenarios in 4.5 minutes on port 5174 with zero failures or skips. Earlier runs exposed test timing around purchase-order navigation, a committed recovery submission and the acknowledged shipment delivery. The test now bounds initial navigation separately from rendering, waits for persisted submission before opening the approval queue and checks the acknowledged delivery by its status filter.

The continuation of Phase 19 ran `mvnw.cmd verify` from another isolated source copy with live PostgreSQL, Keycloak and the patched loopback Python engine. The V73 run failed one of 92 tests at `MISSING_PICK_TASK`. With V74, all 92 tests passed with zero failures, errors or skips and the build packaged Spring Boot. The seeded V2–V74 upgrade passed in the same run.

The V74 authenticated `npm.cmd run test:e2e -- --timeout=240000` passed all eight Edge scenarios in 4.6 minutes with zero failures or skips. The restored development services retained their own ports and database.

The first V75 run on 2026-11-30 IST passed the seeded V2–V75 upgrade and the signed worker-draining check. It ran 94 Java tests with one failure. The new Copilot test called the wrong shipping policy URL and received HTTP 405. The fixtures now use the installed `/policies` route. The follow-up work also rechecks domain permission when serving retained Copilot policy evidence after revocation. An earlier V75 attempt timed out in Keycloak fixture setup before Maven started. `python -m pytest -q` passed 133 tests with one existing AnyIO deprecation warning, and `python -m pip check` passed. The V75 frontend production build passed with a 9.99 kB minified Administration chunk.

After three focused signed tests passed, the corrected V75 source passed all 94 Java tests with zero failures or skips in `mvnw.cmd verify` on 2026-11-30 at 13:01 IST. Verification used live PostgreSQL and Keycloak, the loopback Python engine and a separate backend build directory. The seeded V2–V75 upgrade passed again and preserved the catalog.

The full V75 Edge run on 2026-11-30 passed seven of eight scenarios, including administration and receiving through dispatch. The viewer scenario reached its overall timeout and raised an error while deleting fixtures. The December 6 rerun safely removed its remaining exact browser fixture. Six of eight scenarios passed in that rerun. The viewer hit its longer timeout, and the receiving-to-dispatch scenario timed out in sign-in setup. Windows reported under 100 MiB of available physical memory during the run. A later named scenario step located the separate viewer failure before teardown.

The role picker loaded only the first 100 roles, and Warehouse Viewer was outside that page. The picker now searches code and name through the secured IAM endpoint and paginates results. On 2026-12-06 IST, six focused Java tests passed in `mvnw.cmd verify` with signed Keycloak users and isolated PostgreSQL. The production frontend build passed. The focused authenticated Edge viewer scenario passed in 59.4 seconds with a prebuilt frontend and the rebuilt V76 backend. Its separately bounded fixture cleanup passed. The isolated cleanup removed 93 accumulated synthetic inventory approver roles and verified none remained. Approval tests now register their created roles for teardown.

The 2026-12-06 focused V76 `mvnw.cmd verify` used live Keycloak authorization-code and PKCE exchanges and isolated PostgreSQL. Three of four tests passed. The two policy-focused tests and the seeded V2–V76 upgrade passed. The automation scenario returned `ENGINE_TIMEOUT` while reading its registered Support template before reaching its draft assertions. It retained a partial investigation with the timeout in the evidence history. An authenticated preflight on the next run observed Python readiness after 35,156 ms and a successful parser validation in 226 ms. The isolated automation rerun passed with zero failures or skips, and Maven packaged the V76 JAR at 09:42 IST. The application deadlines remain at their existing values.

The full V76 `mvnw.cmd verify` run finished at 10:13 IST on 2026-12-06 with 96 passed, zero failed and zero skipped. It packaged Spring Boot and repeated the seeded V2–V76 upgrade. The loopback engine became ready in 10,606 ms and validated the warmup query in 88 ms. All eight authenticated scenarios passed in 2.4 minutes with `npm.cmd run test:e2e -- --timeout=240000` against the prebuilt frontend. A separate demo run timed out during sign-in setup. The isolated retry used the Phase 19 checkout and passed its authenticated receiving-to-dispatch scenario in 1.2 minutes at 13:56 IST. Cleanup verified the demo tenant was removed and both unrelated browser tenants were preserved. Reconciliation after browser cleanup found zero matching acceptance fixtures or disposable databases.

On 2026-12-06 the existing development services were restored after their listeners exited. The Phase 18 JAR matched the recorded SHA-256 checksum and started with Flyway disabled. Keycloak discovery on 8180, backend readiness on 8082 and the frontend proxy on 5173 returned HTTP 200. The backend returned HTTP 401 for an anonymous application identity request. The development database remained at V70. The account binding is verified and the owner's interactive sign-in remains unverified.

The synthetic `node scripts/benchmark-warehouse-reads.mjs --engine` run completed 210 reads at 41.6 requests per second and zero errors. Median latency was 36.59 ms and P95 was 82.76 ms. The backend working set changed from 170.8 MiB to 357.9 MiB. Both boundary samples reported zero visible lock waits and pending pool requests. A separate 30-request parser sample measured 6.18 ms median and 11.76 ms P95 with zero errors. [Benchmark details](docs/production-operations.md#signed-api-read-baseline)

The V76 rerun recorded 210 signed reads with two clients, 57.99 requests per second, a 31.66 ms median, a 53.49 ms P95 and zero errors. All seven during-run samples recorded zero visible lock waits, zero pending pool requests and zero database timeouts. The backend working set changed from 234.3 to 298.6 MiB. The 30-request parser sample passed with a 4.78 ms median and a 6.86 ms P95. The successful Edge workflow also timed eight real write responses and one acknowledged scheduler delivery. [Benchmark details](docs/production-operations.md#signed-api-read-baseline)

The V74 `database/verify-postgres-backup.ps1 -CheckIndex` run wrote 10,003,192 bytes in 14,130 ms and restored them in 36,483 ms. The restored catalog relationships, scheduler evidence, correlation and migration checksums matched the source. The restored B-tree check passed. Verification workers exited, exact-scope demo cleanup and normal browser cleanup passed, and the final check found no matching acceptance fixtures or disposable databases. The staged changes and 146 verification logs and reports returned zero matches for eight configured credential values and signed bearer tokens.

The V76 `database/verify-postgres-backup.ps1 -CheckIndex` run on 2026-12-06 IST wrote 10,597,333 bytes in 11,228 ms and restored them in 28,847 ms. Catalog scope and the restored B-tree check passed. At that checkpoint the isolated database was at V76 and the development database at V70. Read-only reconciliation found zero fixtures matching the existing cleanup checks and zero disposable databases.

On 2026-12-06 IST, four focused `mvnw.cmd verify` tests passed against isolated PostgreSQL and signed Keycloak identities. They verified receiving and inventory draft activation, receipt policy pinning, independent approval of a pending inventory adjustment, the existing shipping and outbound draft checks and a seeded isolated upgrade from V2 to V77. The full `mvnw.cmd verify` run finished at 14:11 IST and passed 97 tests with zero failures or skips. `npm.cmd run build` passed for the updated Administration workspace. Python `pip check` found no broken requirements and `python -m pytest -q` passed all 133 tests with one existing AnyIO deprecation warning. The first Edge run used a bundle built for the development realm and could not sign in at the isolated origin. After building for the test realm, `npm.cmd run test:e2e -- --timeout=240000` passed all eight scenarios in 2.1 minutes. The Console scenario created, validated, activated and retired shipping drafts from the UI and navigated to the published policy from Copilot.

The V77 `database/verify-postgres-backup.ps1 -CheckIndex` drill wrote 11,157,240 bytes in 5,904 ms and restored them in 19,528 ms. Catalog scope, the seeded scheduler result, Flyway history and the selected restored B-tree passed. The isolated Postgres check found no matching fixtures or disposable databases after cleanup. Development remained at V70. The staged policy changes and 315 verification logs and reports returned zero matches for eight configured credential values and signed bearer tokens.

The V77 `node scripts/benchmark-warehouse-reads.mjs --engine --reservations` run followed a passing signed Edge receiving-to-dispatch scenario. The mixed read workload completed 210 reads at 70.06 requests per second and recorded a 26.60 ms median, 45.65 ms P95, 59.89 ms pooled P99 and zero errors. Two clients completed 400 writes against one balance at 60.17 requests per second without errors. Median, P95 and P99 were 33.90, 70.10 and 87.33 ms for reservation and 24.26, 48.69 and 64.93 ms for release. All 200 reservations were released with no change to physical inventory or stock ledger entries. Thirteen during-write observations recorded at most one visible lock wait and no pool waits or database timeouts. The combined backend working set measured 378.1 MiB before and 389.4 MiB afterward. Workers stopped before cleanup and reconciliation verified that the development database remained V70 and the isolated database V77. [Workload method and limits](docs/production-operations.md#same-balance-reservation-workload)

The final V77 `mvnw.cmd verify` run finished at 14:28 IST. It passed 98 tests with zero failures or skips and repeated the seeded isolated V2–V77 upgrade. Loopback engine readiness took 6,276 ms and the parser preflight took 41 ms at the existing PostgreSQL lock and statement limits. The subsequent `npm.cmd run test:e2e -- --timeout=240000` passed all eight authenticated Edge scenarios in 2.2 minutes against the same backend package. Verification processes stopped before cleanup, and reconciliation found zero matching synthetic fixtures or disposable databases. The development frontend and backend health checks returned HTTP 200 and Oracle retained port 8080.

The 2026-12-06 IST V78 `mvnw.cmd verify` run finished at 14:51 IST. It passed all 99 tests with zero failures or skips against isolated PostgreSQL and real Keycloak and repeated the seeded V2–V78 upgrade. The expanded wave test verified that planned waves keep their activation protection while held, and that they can resume and release with the original revisions. Both ordinary and test-realm `npm.cmd run build` passed. The focused authenticated Console Edge scenario passed in 22.8 seconds, and the full `npm.cmd run test:e2e -- --timeout=240000` run passed all eight scenarios in 2.1 minutes. `pip check` found no broken requirements and `python -m pytest -q` passed 133 tests with the existing AnyIO deprecation warning. The workers stopped before fixture cleanup. Reconciliation verified zero matching acceptance fixtures and disposable databases, with development at V70 and the isolated test database at V78.

The V78 `database/verify-postgres-backup.ps1 -CheckIndex` drill wrote 11,749,371 bytes in 5,524 ms and restored them in 17,749 ms. The restored catalog, scope, scheduler evidence, migration history and selected B-tree passed. Reconciliation after the drill confirmed that both disposable databases were removed. The staged changes and local verification logs passed a credential and bearer scan.

On 2026-12-06 IST, the full V79 `mvnw.cmd verify` run finished at 19:10 IST with 101 passed, zero failed and zero skipped. The isolated frontend `npm.cmd run build` passed and `npm.cmd run test:e2e -- --timeout=240000` passed all eight authenticated scenarios in 2.2 minutes. Python `pip check` passed and `python -m pytest -q` passed 133 tests with the existing AnyIO deprecation warning. One earlier focused attempt failed to compile because the new history query called the wrong pagination method. The corrected build passed. The supplemental `MasterMigrationUpgradeTest` passed from V2 through V79 with the original catalog rows, two V78 putaway strategies and a V78 draft. The older strategy stayed inactive and the newer one stayed active. The runtime role cannot update publication revisions.

The V79 launcher started and verified the managed backend on 18082, frontend on 5174 and authenticated Python engine on 18083. The signed frontend request verified the isolated database and a sampled instance health result. The stop command gracefully stopped the three managed processes. PostgreSQL, Keycloak, development Spring and Vite and Oracle kept their listener identities. The V79 backup restored 12,111,388 bytes into a disposable database, with dump and restore durations of 5,172 ms and 15,749 ms. Catalog relations, scheduler evidence, Flyway history and the selected B-tree passed.

The first V79 demo attempt timed out while the browser restored its Keycloak session on the picking route. The JVM recorded a scheduling delay or clock leap during the run. The runner stopped services and removed the exact partial demo. The test then split the navigation deadline from the authenticated render wait. The signed retry passed in 1.2 minutes with the original application deadlines. Cleanup verified the demo rows were removed and the final reconciliation found zero matching acceptance fixtures or disposable databases. Development stayed at V70 and verification stayed at V79. The staged diff and 455 verification logs and reports returned zero matches for eight configured credential values and signed bearer tokens.

The isolated backend, frontend and verification workers exited before fixture cleanup. Read-only reconciliation found zero matching synthetic tenants, roles or scoped workflow records and zero backup and upgrade databases. It confirmed V70 in development and V72 in the isolated test database.

The staged changes and 85 verification logs and reports returned zero matches for eight configured credential values and signed bearer tokens.

An earlier shared-target Maven run wrote a non-executable JAR before Windows rejected Boot repackaging. On 2026-11-30 IST the original process had already exited. With explicit authorization, the development backend started from a checksum-matching runtime copy of the restored `554f6b1` JAR. Backend health returned HTTP 200 and `UP` on 8082 with Flyway disabled. After separately authorized startup of the existing Keycloak and Vite services, the Vite proxy returned HTTP 200 for health and HTTP 401 for anonymous `/api/v1/me`. Edge verified the sign-in redirect to the expected Keycloak realm with PKCE. The realm initially had zero enabled person profiles in the application database. The user specifically authorized binding one existing enabled account as the first application administrator. The binding and the global role were verified in PostgreSQL with development still at V70. Credential entry and an authenticated browser session with that development account remain for its owner. The existing PostgreSQL process and Oracle listener stayed running.

#### Phase 19 mandatory acceptance tracking

| Scenario | Local evidence |
| --- | --- |
| 1. Configuration precedence and scope | Signed V73 PostgreSQL tests verified system through zone-process precedence, including inheritance. |
| 2. Invalid configuration rejection | Signed tests denied a wrong value type, a cutoff outside the documented range and a missing zone. |
| 3. Policy activation | Signed verification covers shipping, outbound, receiving, inventory, allocation, wave release, picking, putaway and automation, with replenishment using the wave release policy. Native revisions and draft history remain available. |
| 4. Active workflow protection | Tests cover trailer loads, pinned receipts, pending independent corrections, held and released waves, occupied putaway work, connected automation controllers and the resolved cutoff of a retention job. |
| 5. Unauthorized configuration changes | A signed warehouse viewer could inspect its scope and could not publish a flag. |
| 6. Mandatory controls under feature flags | The retention preview flag controls the optional read after authorization. A viewer still received 403. Archive operations keep their existing job grants and parameters. |
| 7. Local identity provisioning and login | Authenticated Edge provisioned an isolated IAM profile and verified sign-in and warehouse access with the scoped Keycloak viewer. Development separately verified the authorized first administrator binding and Keycloak redirect. The account owner's interactive sign-in remains unverified. |
| 8. Revoked permissions | The signed foundation suite checked that a revoked grant no longer permits its application operation. |
| 9. Tenant and warehouse isolation | The foundation and catalog tests exercised signed access boundaries. The settings suite verified its warehouse viewer could not inspect the company scope. |
| 10. Centralized startup and graceful shutdown | The launcher verified readiness and graceful stop of managed test Spring Boot, Vite and authenticated Python services. PostgreSQL and Keycloak were reused. |
| 11. Port 8082 with Oracle on 8080 | Both ports retained their intended listeners. The frontend proxy returned backend health through 5173. |
| 12. Unrelated process preservation | The launcher left its borrowed services and the Oracle listener running. |
| 13. Secure credential loading | DPAPI supplied local PostgreSQL credentials. The application and script received credentials through process environment or in-memory requests. |
| 14. Synthetic demo creation and cleanup | The signed V79 retry created the expected receipt, ASN, route, 11 stock transactions, two wave releases, two pick tasks, carton, shipment, scheduler execution, delivery, five incidents, controller and dataset. Workers stopped before exact-code removal. The earlier V76 cleanup also preserved two unrelated browser tenants. |
| 15. Isolated backup and restore | The V79 PostgreSQL drill passed into a freshly named disposable restore and removed it afterward. |
| 16. Restored business data consistency | The V79 restore retained catalog scope, scheduler evidence and Flyway migration checksums. |
| 17. Representative performance evaluation | Scheduler and Workbench SQL plans, the V77 single-balance reservation workload and three bounded V79 mixed warehouse runs passed. The mixed runs reported 907 samples, 0 errors, 327 contention observations and a 385 MiB peak backend working set. Rare write operations have three or six observations. |
| 18. Concurrent inventory integrity | Signed isolated regression exercised competing stock reservations and idempotent concurrent shipment confirmations. |
| 19. Metrics and correlation evidence | The protected instance API returned aggregate evidence and matching response correlation IDs. V77 verified that the response count still includes every controlled request after Spring's URI tag cap. |
| 20. Maintenance worker draining | Signed PostgreSQL tests verified that maintenance prevents new claims. A controlled in-flight job finished and saved its terminal result during the shutdown hook while a second job stayed queued. |
| 21. Retention preview safety | The cutoff and scope checks passed with no source removal or archive write. |
| 22. Read-only AI operational diagnostics | Signed tests verified configuration, current and prior policy revisions, maintenance windows, index status and visible lock waits. They denied warehouse-only instance reads, removed prior policy evidence after revocation and refused administrative mutations. The V76 Console scenario followed Copilot's policy history link in Edge. |

### Phase 18 checkpoints

| Checkpoint | Status | Evidence |
| --- | --- | --- |
| 18A Automation schema, permissions and registry | Verified | On 2026-11-29 IST, `MasterMigrationUpgradeTest` passed the seeded upgrade through V70. The signed registry and controller-binding test passed with real Keycloak. |
| 18B Adapter and connection management | Verified | A signed scoped service client connected and sent a heartbeat. The same identity was denied at the other controller, warehouse and tenant. Java acceptance verified recovery using a fresh session and rejected the superseded session. |
| 18C PTL integration | Verified | Signed Java acceptance verified command activation, separate device acknowledgement, rejection of an out-of-order or excessive pick, partial confirmation through Picking, duplicate application and reservation conservation. |
| 18D Sorter and printing | Verified | Signed Java acceptance verified known carton routing, unknown and invalid destination rejection, duplicate scan handling, simulator print acknowledgement, an explicit failure and a reviewed reprint. Existing shipment confirmation and stock assertions also passed. |
| 18E Monitoring and durable processing | Verified for simulator acceptance | The signed tests recorded missing acknowledgements and stale heartbeats, transitioned ambiguous work without resending, and recovered a dispatched print after closing and reopening a gateway instance with one attempt. A signed scoped service invoked the scheduler endpoint. |
| 18F Automation Console | Verified | The production build passed. Authenticated Edge verified warehouse selection, controller registration, PTL activation, heartbeat, delivery, acknowledgement, duplicate event handling and application of verified picks. A scoped viewer could not open the workspace from navigation. |
| 18G Copilot and Support Engineer | Verified | `python -m pytest -q` passed 121 tests and `pip check` passed. Signed Java tests verified read tools, device-control refusal and real PostgreSQL Workbench evidence. Two signed tests passed with live Gemini over synthetic finding evidence. |
| 18H Local acceptance | Verified | 89 Java tests on real PostgreSQL and Keycloak, 121 Python tests and eight authenticated Edge scenarios passed. The seeded V2–V70 migration, isolated fixture reconciliation and credential scan passed. |

The authorized Gemini sandbox used `gemini-3.1-flash-lite`. Support recorded qualified, evidence-linked hypotheses for four synthetic failures. A missing-ack request timed out once and succeeded on a bounded, reviewed retry.

| Synthetic finding | Successful assessment latency |
| --- | ---: |
| PTL acknowledgement missing | 1,849 ms |
| Controller heartbeat stale | 1,423 ms |
| Sorter routing rejected | 1,180 ms |
| Simulated print failed | 856 ms |

On 2026-11-29 IST, `mvnw.cmd verify` passed 89 tests with zero failures or skips and packaged Spring Boot. `python -m pytest -q` passed 121 tests, `python -m pip check` passed, and `npm.cmd run build` built the production frontend. `npm.cmd run test:e2e -- --timeout=240000` passed all eight Edge scenarios with zero failures, skips or flakes in 3 minutes 25 seconds. The final Java and Edge verification ran with a two-processor JVM limit. The Workbench statement limits remained in force. Earlier runs exposed a missing Automation warehouse picker mapping, a cold backend readiness timeout and a transient read-only Recovery engine timeout. The mapping was corrected, the verification harness used a longer readiness window, and the test now allows one fresh read-only investigation on that specific timeout.

Verification wrote only to isolated PostgreSQL databases. The seeded upgrade retained its catalog through V70. After the Edge workers exited, cleanup removed the browser tenants and confirmed zero matching isolated tenants, roles, and automation, support, recovery or prediction fixtures. The development database remained on V2 during the tests. Its Flyway history then recorded a separate V3–V70 upgrade from 14:46:07 to 14:46:22 IST, after verification ended. The final read-only check found V70 in both databases. This milestone did not run migrations against the development database. Verification processes exited. The later-started development services and their active shared PostgreSQL cluster were left running.

The staged changes and 71 verification logs and reports returned zero matches for eight configured credential values and signed bearer tokens.

### Phase 17 checkpoints

| Step | State | Verification |
| --- | --- | --- |
| 17A Foundation and extraction | Verified on isolated PostgreSQL | On 2026-11-29 IST, the foundation and seeded V2–V65 upgrade passed seven tests. The final targeted run passed the seeded V2–V67 upgrade, scoped SQL extraction, warehouse-local date rules and protected analytics history. |
| 17B Synthetic history | Verified | Two captures of the same 120 days and seed 406 produced identical fingerprints. The generated history included 360 wave examples and covered the requested weekday, seasonal and operational scenarios. |
| 17C Forecasting and inventory | Verified in targeted tests | Forecast selection used validation dates and retained an isolated comparison on 24 held-out observations. Live PostgreSQL inventory contained 8 physical and 3 allocatable units. A scenario with demand 11 returned a shortage of 8. Sparse history returned insufficient data. |
| 17D–17E Wave, labor, shipping and anomalies | Verified in targeted tests | The signed wave fixture returned a five-minute capacity estimate. Its real pick task was feasibly assigned in a scenario with sufficient minutes and infeasible with insufficient capacity. The recommendation left actual assignments untouched. The shipment result reflected confirmed status. Python tests independently checked predicted and observed delay, job duration and integration backlog thresholds. |
| 17F Model registry and monitoring | Verified | Signed tests persisted a candidate and checksum, recorded validation, approval and retirement, denied unauthorized and synthetic activation, and retained scoped model and observation history. A reported actual one unit above the forecast produced MAE 1. The engine-off test verified the inventory and wave fallback on existing operational fixtures. |
| 17G Intelligence workspace and Copilot | Verified | Edge captured a synthetic dataset, calculated and inspected a forecast, recorded feedback and opened a linked incident. Signed Copilot returned stored forecast fields. Python checked all registered reads. The frontend build passed. The Intelligence chunk was 20.04 kB minified and the 476.49 kB entry emitted no size warning. |
| 17H Acceptance | Verified locally | `mvnw.cmd verify` passed 85 tests with zero failures or skips. `python -m pytest -q` passed 112 tests and `pip check` passed. `npm.cmd run test:e2e -- --timeout=180000` passed eight authenticated Edge scenarios with zero skips or flakes. The seeded V2–V67 upgrade, nine targeted signed tests with live Gemini and one engine-off fallback test passed. |

### Phase 17 synthetic evaluation

The held-out values below come from the 120-date seed-406 dataset and its 360 wave observations. Demand used 24 held-out dates. Wave models used 72 held-out observations. These figures measure behavior on the generator's assumptions.

| Model | MAE | RMSE | WAPE |
| --- | ---: | ---: | ---: |
| Last-value demand baseline | 21.42 orders | 30.83 orders | 26.60% |
| Seasonal naive demand baseline | 12.04 orders | 13.76 orders | 14.96% |
| Selected seasonal mean | 8.03 orders | 9.72 orders | 9.98% |
| Wave capacity baseline | 26.91 min | 34.30 min | 30.65% |
| Wave ridge candidate | 3.56 min | 4.39 min | 4.05% |

Gemini `gemini-3.1-flash-lite` selected the allowed synthetic-data caveat in 1,390 ms. Spring returned the seven existing stored forecast points without asking the provider to generate measurements. Python rejected fabricated values, unsupported caveats and invalid internal requests. [Intelligence methods and evidence](docs/intelligence.md)

The authenticated regression exposed a first-page assumption in the IAM role fixture. The verified test follows the current paging response, and fixture cleanup removes only generated unassigned browser roles in the isolated database. Java integration tests disable the operational worker in their test contexts. Edge used its worker during verification and its backend stopped before dependent fixtures were removed. The scheduler cleanup error from Phase 16 did not recur.

Read-only checks confirmed V2 in the development database, V67 in the isolated database and zero matching acceptance tenants, browser roles, recovery requests, support incidents, intelligence datasets and predictions. Verification services stopped. The staged changes and 42 verification logs and reports returned zero matches for eight configured credential values or signed bearer tokens.

### Phase 16 checkpoints

| Step | State | Verification |
| --- | --- | --- |
| 16A Recovery database and permissions | Verified on isolated PostgreSQL | On 2026-11-29 IST, `mvnw.cmd -Dtest=MasterMigrationUpgradeTest,LocalPostgresTest verify` passed six tests with zero skips. The isolated V2–V63 upgrade retained the seeded catalog. Database grant tests confirmed runtime protection for registry, approval and execution history. |
| 16B Typed proposals | Verified | On 2026-11-29 IST, `python -m pytest -q` passed 99 tests and `pip check` passed. Timeout, unregistered action, invented ordinal, type mismatch and extra parameter checks passed. Four live, signed synthetic recovery workflows passed on Gemini `gemini-3.1-flash-lite`. |
| 16C–16E Approval and execution | Verified in the targeted signed run | All four business actions ran through their existing services. The signed cases covered independent approval, revoked grants, stale versions and policy, expiry, leases, deduplication, shipment acknowledgement and unchanged stock. Earlier targeted runs exposed an omitted fixture cleanup dependency and an ambiguous Copilot routing phrase. Both passed after correction. |
| 16F–16G Verification and Control Center | Verified | Signed verification linked the later support report and distinguished incomplete evidence from verified recovery. The production build and all eight authenticated Edge scenarios passed. Edge drafted, submitted, approved and explicitly ran a wave replan, rejected an altered execution target and retained the open incident. |
| 16H Full acceptance | Verified locally | `mvnw.cmd verify` passed 83 Java tests on real PostgreSQL and signed Keycloak identities, with zero failures or skips. `npm.cmd run test:e2e -- --timeout=180000` passed eight Edge workflows with zero skips or flakes. Both builds, four targeted live Gemini workflows and the seeded V2–V64 upgrade passed. |

The signed Phase 16 workflows exercised production code against synthetic records in isolated PostgreSQL. The Console test exercised rejection, execution without approval, an expired approval, policy and business-version staleness, a held job, concurrent execution, duplicate receipt reuse, reconciliation of an expired persisted lease and closure gating. Integrator exercised an independent reviewer, cross-tenant and cross-warehouse denial, subsequent reviewer grant revocation, retry of the same accepted message and one resulting inbound purchase order. The shipment workflow reused the original event ID, received a matching live loopback acknowledgement and retained the original stock deduction count. The WBA workflow created a new plan revision while preserving physical stock and zero reservations. The HTTP and Python checks rejected unsupported commands, forged evidence selections and unsolicited execution parameters.

On 2026-11-29 IST the final live Maven run passed four signed Gemini scenarios, with zero failures or skips. `gemini-3.1-flash-lite` returned the exact allowed action and ordinal for every synthetic candidate.

| Live proposal | Engine round trip |
| --- | ---: |
| Console health-check retry | 8,511 ms |
| Integrator inbound message retry | 1,308 ms |
| Integrator shipment delivery replay | 1,004 ms |
| WBA wave replan | 1,586 ms |

The full `mvnw.cmd verify` and the targeted live runs used isolated PostgreSQL 18.4 and real Keycloak tokens on Java 21. An intermediate combined run inherited the live-test flag. The separated run passed all 83 tests. Its enabled scheduler recorded one teardown race as a synthetic warehouse was deleted. The targeted `mvnw.cmd -Dtest=ConsoleAcceptanceTest -Dwarehouse.operations.worker-enabled=false verify` rerun passed eight tests with no scheduler error. Edge exercised the real scheduler worker in its own run.

The browser fixture cleanup scripts ran successfully. Read-only database checks confirmed V64 and zero matching acceptance tenants, recovery requests or support incidents in `warehouse_os_test`, and V2 in the development database. Verification services stopped. The staged changes and 49 verification logs and reports contained zero matches for eight configured credential values or signed bearer tokens.

### Phase 15 checkpoints

| Step | State | Verification |
| --- | --- | --- |
| 15A Incident database and permissions | Verified locally | On 2026-11-28 IST, `mvnw.cmd -Dtest=MasterMigrationUpgradeTest,LocalPostgresTest verify` passed five tests with zero skips. The isolated V2–V59 upgrade retained the seeded catalog. PostgreSQL denied the diagnostic login access to `support` and denied runtime edits to evidence and history. An initial permission-code check rejected a hyphenated code and rolled back V59. The corrected migration passed. |
| 15B Incident lifecycle and APIs | Verified for signed scheduler workflow | The Keycloak fixture submitted, assigned, revised, commented, verified, closed and reopened the incident. It rejected stale triage and early closure. The route now uses the existing authenticated API chain. |
| 15C Investigation planner and orchestration | Verified for five synthetic workflows | Persisted plans used fixed steps, source permissions and an explicit sequence. The scheduler test rejected an out-of-order call. The focused V62 run passed six Java tests, including the seeded upgrade and five signed workflows. |
| 15D Evidence and timeline | Verified locally | On 2026-11-29 IST the broader isolated run passed 17 Java tests with zero skips, including the seeded V2–V62 upgrade, inbound, variance, wave, replenishment, load, shipment-delivery, scheduler and integration evidence. |
| 15E Root cause and impact | Verified locally with deterministic rules | Signed tests confirmed linked replenishment, closure verification, failed delivery and integration validation causes. A deliberately conflicting attempt stayed unknown. Manual verification passed for inventory, wave, replenishment, loading and scheduler fixtures. |
| 15F Known errors, runbooks and review | Verified for the signed publication workflow | Publication, stale revision denial, feedback, current visibility and retirement passed. Embedded instructions remained outside investigation facts. |
| 15G React and Copilot | Verified locally | Production build and all eight authenticated Edge scenarios passed. Edge submitted an incident, added a comment, ran its checked plan, inspected the review-only report, and opened the publication workspace. Copilot routing and registered read permissions passed Java and Python checks. |
| 15H Full acceptance | Verified locally | Full Java regression passed 81 tests with zero skips. Python passed 89 tests and the dependency check. All seven signed Gemini scenarios passed across runs on the final prompt revision. Edge passed eight scenarios with zero skips or flakes. The V2–V62 isolated upgrade preserved the seeded catalog. |

### Phase 14 checkpoints

| Step | State | Verification |
| --- | --- | --- |
| 14A Diagnostic catalog and separate database login | Verified foundation | On 2026-11-28 IST, four focused PostgreSQL tests passed at V57. The final `MasterMigrationUpgradeTest` preserved seeded catalog rows in the isolated V2–V58 upgrade. |
| 14B Schema discovery and dictionary | Verified locally | Signed checks returned permission-filtered columns, relationship metadata, glossary and index evidence. Search retained the same catalog revision. |
| 14C SQL generation and AST validation | Verified locally | All 81 Python tests passed. All six live Gemini proposals passed independent validation and returned the expected PostgreSQL fixture counts. An earlier unapproved schema was rejected before execution. |
| 14D Restricted query execution | Verified locally | Signed tests covered warehouse isolation with two locations, old and changed validations, role revocation, denied exports, bound values and independent PostgreSQL restrictions. V58 passed on a catalog warehouse with no operating configuration row. |
| 14E Diagnostic query library | Verified locally | The signed fixture validated and executed all 20 registered templates. The index template returned real PostgreSQL index flags from approved sources. |
| 14F React SQL Workbench and Database Explorer | Verified locally | TypeScript and Vite built successfully. The eight-scenario authenticated Edge regression included workbench execution, validation rejection, saved queries, CSV export and explorer navigation. |
| 14G Copilot and result evidence | Verified locally | The scoped registry exposes approved metadata and template reads. Gemini explained the authorized job result using only approved projection metadata and a result-presence flag. |
| 14H Regression and acceptance | Verified locally | Java, PostgreSQL, live Keycloak, Python, authenticated Edge and live Gemini checks passed. Capability 21 remains partial pending full incident investigation. |

### Phase 13 checkpoints

| Step | State | Verification |
| --- | --- | --- |
| 13A AI schemas and Python setup | Verified | On 2026-11-28 IST, the original four focused PostgreSQL tests passed. The seeded V2–V54 upgrade passed in the regression run. The Python virtual environment passed dependency checks. PostgreSQL confirmed 18 tools and denied direct reply updates at V54. |
| 13B Spring gateway and IAM | Verified locally | The targeted signed suite rejected anonymous and invalid tokens, enforced owner-only history across two real identities and denied cross-tenant and cross-warehouse requests. Grant revocation took effect with an already-issued token. |
| 13C Structured orchestration and provider | Verified | Gemini `gemini-3.1-flash-lite` passed the synthetic matrix with seven live classifications and two local decisions. All 51 Python tests passed, covering malformed envelopes, rejected labels, opt-in configuration and disabled external tracing. |
| 13D Read-only tools and navigation | Verified locally | Signed PostgreSQL reads returned a real job execution. The scoped operator lacked access to the job tool. Navigation returned the Wave Planner identifier. Contract tests rejected unknown tools, forged arguments and invalid link parameters. |
| 13E Knowledge Center | Verified locally | PostgreSQL reported `vector` unavailable. The signed test verified full-text retrieval, document citations, administrator-only access, masking, untrusted instructions and history after deactivation. |
| 13F React and contextual insights | Verified locally | TypeScript and Vite built successfully. Authenticated Edge verified sidebar context, current shipment evidence, review-only proposals, links, feedback, erasure, keyboard dismissal, and knowledge publication and search. |
| 13G Audit and safety evaluation | Verified locally | Correlated tool success and denial, feedback, permission-aware caching, retention erasure and a review-only job proposal passed the targeted PostgreSQL and Keycloak suite. The job state and row count stayed the same. |
| 13H Regression and acceptance | Verified | The implementation baseline passed 72 JVM tests and eight Edge scenarios across runs. Final live acceptance passed the nine-scenario smoke, 51 Pytest cases, five focused JVM tests and the signed Edge workflow. Coverage is 19 of 24 verified groups. |

### Phase 12 checkpoints

| Step | State | Verification |
| --- | --- | --- |
| 12A Scheduler and integration database foundation | Verified | On 2026-11-28 IST, the four focused PostgreSQL and upgrade tests passed at V47. The latest disposable V2–V51 upgrade also retained the seeded catalog and verified runtime write restrictions on source payloads, alert history and outbox events. |
| 12B Persistent scheduler and registered jobs | Verified | Signed-token tests passed dependency cycles, holds, maintenance, competing claims, stale lease recovery with a fresh queue instance, cancellation semantics, timeout, anchored catch-up and archived log retention. Cron and interval tests passed. |
| 12C Hosts, Action Portal and health checks | Verified | Live tests measured health, observed stale host heartbeats, deduplicated timeout alerts and saved authorized acknowledgements against PostgreSQL. |
| 12D Inbound integration gateway | Verified | Signed Keycloak client credentials processed real JSON and CSV purchase orders, rejected conflicting duplicates, masked sensitive fields and verified revoked access. An intermediate test cleanup error was corrected. |
| 12E Outbox delivery and recovery | Verified | Live PostgreSQL and real HTTP to a simulated loopback system verified stable IDs, a missing acknowledgement, expired lease, dead letter, manual replay and a checkpoint only after the matching acknowledgement. |
| 12F Console and Integrator workspaces | Verified | Edge verified scoped viewer denial, a Console health job with an actual result and log, external system registration, and an acknowledged Integrator delivery for the real browser shipment. |
| 12G Operational diagnostics and documentation | Verified | Three bounded read-only SQL statements ran as the runtime role. The queries returned scoped reconciliation findings and matched the browser shipment event to its acknowledgement and checkpoint. |
| 12H Full regression and milestone acceptance | Verified | 67 backend tests and eight authenticated Edge tests passed with zero failures or skips. Both builds and the seeded V2–V51 upgrade passed. Test fixtures were removed and verification services stopped. |

### Phase 11 checkpoints

| Step | State | Verification |
| --- | --- | --- |
| 11A Shipping, loading and yard schema | Verified | V39–V45 applied. The isolated V2–V45 upgrade retained the seeded catalog and validated the migration history. |
| 11B Shipment and load planning | Verified | Live PostgreSQL and Keycloak accepted confirmed staged demand, rejected duplicate membership and an undersized trailer, serialized competing load assignments, and assigned the second shipment by rule. |
| 11C Trailer assignment and RF loading | Verified | Live checks rejected conflicting shared dock appointments, incorrect scans and duplicate scans. Successful load, unload and reload preserved on-hand. V44 retains scoped location integrity through the carton lifecycle. |
| 11D Verification, exceptions and closure | Verified | Tests covered missing cartons, a blocking exception, short shipment, resolved exceptions, closure, reopening before confirmation, and reopening denial after shipment. |
| 11E Atomic shipment confirmation | Verified | An induced counter mismatch rolled back the confirmation, ledger and outbox writes. Concurrent same-key confirmation returned one result. Partial and full shipments deducted 2 and 3 units respectively, closed commitments and completed the wave. |
| 11F Dispatch and documents | Verified | Dispatch required current confirmations and a manifest, then released the dock without further stock deduction. The backend exercised all six internal document types. |
| 11G Frontend, diagnostics and events | Verified | The authenticated Edge workflow confirmed the real receipt-to-dispatch flow and warehouse viewer controls. Read-only SQL tied the confirmed unit to a negative stock delta, completed wave, departed load and correlated outbox event. |
| 11H Full regression and milestone acceptance | Verified | All 62 backend tests and seven authenticated Edge tests passed. Both builds, the seeded V2–V45 upgrade and runtime SQL diagnostics passed. Acceptance tenants were removed and verification services stopped. |

### Phase 10 checkpoints

| Step | State | Verification |
| --- | --- | --- |
| 10A Shared tasks and execution schema | Verified | Live signed-token tests passed exclusive claims, scoped authority, task grouping, start, hold, resume, exception history and task outbox evidence. V31 and the isolated upgrade passed. |
| 10B Replenishment and task dependencies | Verified | For a released allocation, RF confirmation moved stock and relocated the same reservation. The live test verified capacity, wrong scans, blocked dependent work, replay, and physical quantity conservation. The seeded V2–V32 upgrade passed. |
| 10C Picking and RF confirmation | Verified | Live tests covered each, case and whole-pallet picks, wrong item and location denial, lot and serial checks, incremental scans, replay, over-pick denial, cancellation contention, physical reversals, protected counters and conserved stock. |
| 10D Short picks and recovery | Verified | Live cases verified rollback when suspect stock lacked a hold, controlled backorder, a real recount and locked retry, reallocation against alternate stock, and RF replenishment of the same recovered reservation. |
| 10E Packing, cartonization and labels | Verified on PostgreSQL | V35–V37 and the live backend suite passed dimensional rejection, pack quantity validation, idempotence, sealing, reopening, reversing and repacking, and scoped internal label reprints. |
| 10F Staging and wave execution monitoring | Verified on PostgreSQL | The live receipt-to-stage fixture confirmed sealed-carton assignment, staging scan replay, measured fulfillment progress and unchanged on-hand. |
| 10G Frontend, diagnostics and events | Verified | Edge completed the receipt-to-staging workflow and label preview. Both bounded diagnostic queries ran as the runtime role. Correlated audit and outbox records matched the confirmed pick, pack, label and staging events. |
| 10H Full regression and milestone acceptance | Verified | 62 backend and seven authenticated Edge tests passed with zero failures or skips. Both builds and the seeded V2–V38 upgrade passed. |

### Phase 9 checkpoints

| Step | State | Verification |
| --- | --- | --- |
| 9A Schema, templates and policies | Verified | The isolated V2–V30 upgrade retained the seeded catalog and verified restricted outbound counter grants. Signed-token tests exercised template and policy creation and template capacity. |
| 9B Membership and order selection | Verified | Signed-token tests verified manual and automatic membership, advisory competing drafts, scoped order filters and capacity. Edge verified fractional line selection and removal. |
| 9C Allocation preview | Verified | Live assertions verified shared supply, FIFO and FEFO, shelf life and lot, case and pallet factors, existing reservations, holds and quarantine. |
| 9D Shortages and replenishment | Verified | Strict and partial behavior, managed backorders, and pick-face shortage with reserve coverage passed. Qualified stock produced a new plan and planning created no reservations or pick tasks. |
| 9E Release, reservations and tasks | Verified | Live PostgreSQL committed a firm reservation, scoped outbound counter, ready pick work, audit and outbox. Replay returned the original release. Failure rolled back successful mutation evidence and retained a separate failed attempt. |
| 9F Concurrency and cancellation | Verified | Signed-token tests passed competing waves and demand, concurrency with hold, cancellation, inventory movement and adjustment, and cancellation of pristine tasks only. |
| 9G Frontend and diagnostics | Verified | TypeScript and Vite built successfully. Edge verified filtered selection, demand summary, preview, release confirmation, ready picks, cancellation and scoped read-only access. Both bounded SQL statements ran as the runtime role. |
| 9H Full regression and acceptance | Verified | 56 backend and seven authenticated Edge tests passed with zero failures or skips in the final runs. Both builds and the seeded V2–V30 Flyway upgrade passed. |

### Phase 8 checkpoints

| Step | State | Verification |
| --- | --- | --- |
| 8A Outbound schema and domain model | Verified | V25 applied on PostgreSQL. The disposable V2–V25 upgrade preserved seeded records and verified all 19 outbound tables, append-only status history, and restricted execution counters. |
| 8B Order intake, import and validation | Verified | Live tests covered manual intake, single-order replay and conflicts, bulk JSON and CSV, persisted errors, scoped retry, base UOM, dates, and destination snapshots. |
| 8C Order lifecycle | Verified | 42 backend tests passed. Verified hold and release, one winner under concurrent amendments, split conservation, backorder reopening, partial and full cancellation, history and transactional outbox. |
| 8D Wave eligibility and warehouse policies | Verified | All 43 backend tests and the isolated V2–V26 upgrade passed. The preview used the configured local date, invalidated stale policy results, and respected strict and partial shortage rules without changing stock or reservations. |
| 8E Outbound Planner and operational frontend | Verified | TypeScript and the production bundle passed. Edge created and validated demand, held and released it, filtered and evaluated planner selection, opened the order detail link, and reviewed partial JSON import failure. The scoped viewer could browse permitted orders. |
| 8F Diagnostics and event contracts | Verified | All 44 backend tests passed through V27, including all 11 diagnostic codes and missing confirmation evidence. All three bounded read-only SQL templates ran as the runtime role. |
| 8G Full regression and acceptance | Verified | 47 backend and seven authenticated Edge tests passed with zero failures or skips in the final runs. Both builds passed. The isolated V2–V27 upgrade preserved the seeded catalog. |

### Phase 7 checkpoints

| Step | State | Verification |
| --- | --- | --- |
| 7A Central inventory engine | Verified | V18, 32 backend tests with live Keycloak, receipt and putaway regression, signed ledger deltas, staged stock and availability, and isolated V2–V18 upgrade passed. |
| 7B Reservations and availability | Verified | V19 and all 33 backend tests passed. Two simultaneous reservations could not overcommit one balance. Consumption replay, outstanding quantity, expiry, and the V2–V19 upgrade passed. |
| 7C Adjustments, holds and approvals | Verified | V20 and all 34 backend tests passed. Adjustments were signed and idempotent, separate approval and restricted execution were enforced, and holds preserved existing commitments. |
| 7D Movements and partial LPN operations | Verified | V21 and 35 backend tests passed. Reserved capacity, scanner validation, whole-LPN movement, split conservation and movement events were verified. |
| 7E Counts and physical inventory | Verified | Blind tasks, movement blocks, idempotent scans, independent recount and approval, physical session closure, and count events passed live tests. |
| 7F Reconciliation, aging and expiry | Verified | All 38 backend tests and the isolated V2–V23 upgrade passed. CSV and JSON import, base-UOM comparison, timing and receipt evidence, duplicate rejection, near-expiry alerts, and expired allocation restrictions were verified. |
| 7G Frontend and diagnostics | Verified | V24, the production build, the scoped fault-injection test and the read-only diagnostic SQL passed. Edge completed RF movement and counts, linked transaction audit, and CSV reconciliation. |
| 7H Full regression and acceptance | Verified | 39 backend tests and six authenticated Edge tests passed with zero failures or skips. Both builds passed and a disposable V2 database upgraded through V24 with the seeded catalog intact. |

### Phase 6 checkpoints

| Step | State | Verification |
| --- | --- | --- |
| 6A Foundational inventory and receiving policies | Verified | V11 with the V13 policy-width correction. Signed-token tests verified revisioned policies, location profiles, scoped reads, and immutable history grants. |
| 6B Purchase orders and ASNs | Verified | Signed-token tests verified V12, master-data selection, quantity changes, UOM conversion, replay, duplicate imports, cartons, pallets, and cancellation. |
| 6C Appointments and shipments | Verified | Signed-token tests verified V13, overlap denial, dock compatibility, arrival, completion, and arrival outbox persistence. |
| 6D Receiving engine | Verified | V14 and all 29 backend tests passed. Concurrent retries credited stock once, competing scans respected tolerance, and carton, lot, serial, LPN, damage and confirmation checks passed. |
| 6E Quality and receiving exceptions | Verified | V15 and all 30 backend tests passed. Inspection results, quarantine, held following failure, discrepancy resolution, inventory status history and events were verified. |
| 6F Directed putaway | Verified | V16 and 31 backend tests passed. Concurrent planning respected weight and volume reservations. Cancellation through an exception released capacity, RF confirmation moved the balance once, and the warehouse total stayed constant. |
| 6G Frontend, diagnostics and events | Verified | V17, all seven diagnostic checks, durable outbox contracts, production client, scoped inbound navigation, and authenticated RF workflows. |
| 6H Full regression and acceptance | Verified | 32 backend tests and six Edge tests passed with no failures or skips. Both builds passed. A disposable V2 database upgraded through V17 with the seeded catalog intact. |

### Phase 5 checkpoints

| Step | State | Verification |
| --- | --- | --- |
| 5A Item master and categories | Completed | Flyway V6 applied to isolated PostgreSQL from V5. All 19 checkpoint tests passed with live Keycloak. Edge created a category and linked and edited an item. |
| 5B Units, packaging, dimensions, barcodes | Completed | Flyway V7 applied from V6. All 20 checkpoint tests passed, including decimal fidelity, packaging rules and UPC/EAN collisions. Edge created each item attribute. |
| 5C Warehouse configuration and storage rules | Completed | V8 and live tests passed assigned-item projection, cross-scope denial, disabled and revoked access, storage and zone rules, audit scope and database foreign keys. Edge maintained warehouse settings. |
| 5D Trading partners, addresses, and routes | Completed | V9 applied from V8. All 22 checkpoint tests passed. HTTP verified all six resource types. Edge created a supplier. |
| 5E Reason codes and quality checks | Completed | V10, reason-code lifecycle, deterministic missing data and invalid conversion detection, and filtered audit history passed signed-token tests. Edge created a reason code and inspected quality findings and before/after history. |
| 5F Full regression and acceptance | Completed | 24 Maven tests and five authenticated Edge tests passed with zero failures or skips. Both builds passed. Flyway upgraded a disposable V2 database through V10 and preserved its catalog fixtures. |

## Completion

**95.83% verified**, from 23 of 24 equal-weight capability groups. CI/CD and deployment is partial. Partial groups contribute zero to completion.

| ID | Capability group | Status | Evidence or remaining scope |
| --- | --- | --- | --- |
| 01 | Windows workspace and build setup | Completed | Git, Java 21, Maven Wrapper, Node, and local builds verified. |
| 02 | Spring Boot startup and health | Completed | Standalone and PostgreSQL profiles passed health checks. |
| 03 | PostgreSQL and Flyway setup | Completed | The seeded upgrade through V79 and separate owner, runtime and diagnostics grants are verified on isolated PostgreSQL. The original development database was backed up, rehearsed and upgraded to V79. |
| 04 | Tenant and company catalog | Completed | Signed-token CRUD, conditional writes, and audit snapshots passed on PostgreSQL. |
| 05 | Warehouse, zone, and location catalog | Completed | Authenticated CRUD, warehouse-scoped filtering, selection, and cross-scope denial passed. |
| 06 | Catalog API contract | Completed | Signed bearer authentication, paging, validation, restricted deletes, and stale-update rejection passed. |
| 07 | React catalog administration | Completed | Real Keycloak login and protected routes, warehouse picker, management controls, and catalog regression passed in Edge. |
| 08 | Local automated verification | Completed | 89 backend tests, 121 Python tests and eight authenticated Edge scenarios passed. Both Phase 18 builds passed. |
| 09 | Item and trading partner master data | Completed | All 15 master tables and APIs, scoped controls, browser maintenance, history, and deterministic quality checks verified. |
| 10 | Warehouse configuration and policies | Completed | Signed tests verified typed scoped settings, precedence, inheritance, immutable history, audit evidence, feature flag authorization and active-workflow safeguards. The Administration editor exercised native draft publication across nine policy implementations. Replenishment shares the wave release policy. |
| 11 | Operational and security audit trail | Completed | Catalog and IAM mutations, actor-attributed denials, before/after values, correlations, history UI, and restricted runtime grants are verified. |
| 12 | Identity and access management | Completed | Live Keycloak discovery, signed tokens, PKCE login, refresh and logout, scoped permissions, revocation, and IAM screens passed. |
| 13 | Inbound and putaway | Completed | PO/ASN planning, dock and shipment transitions, idempotent receiving, quarantine, capacity reservations, RF task execution, audit and outbox verified. |
| 14 | Inventory | Completed | Live tests verified the ledger, reservations, adjustments, holds, movements, counts, reconciliation, aging, expiry and diagnostics. Edge verified permission controls and end-to-end inventory workflows. |
| 15 | Outbound order management | Completed | Validated demand, manual and external intake, batch retry, lifecycle commands, policy-based eligibility and scoped diagnostics passed local acceptance. |
| 16 | Waves and allocation | Completed | Templates, scoped line selection, shared allocation plans, shortages, controlled reservation-backed release, safe cancellation, audit, events and diagnostic evidence passed local acceptance. |
| 17 | Picking and packing | Completed | Exclusive work claims, reserved replenishment, grouped RF picks, recovery and reversals, cartonization, packing, labels and staging passed local acceptance. |
| 18 | Loading and shipping | Completed | Scoped staged shipment and load planning, RF moves, verification, closure and reopening, atomic shipment proof, partial and full fulfillment, manifest generation, gate dispatch and deterministic diagnostics passed local acceptance. |
| 19 | Integrations and scheduled jobs | Completed | Local persistent schedules, leases, jobs and alerts, scoped signed intake, versioned interfaces, masked history, approved HTTP delivery, acknowledgement, retry and replay passed acceptance. |
| 20 | AI Copilot | Completed | Chat, registered reads, navigation, Knowledge Center and contextual analysis passed local regression. Live Gemini smoke, signed gateway checks and the authenticated browser proposal passed with synthetic fixtures. |
| 21 | Database-aware incident investigation | Completed | Signed PostgreSQL, authenticated Edge and live Gemini samples verified scoped incident management, resumable plans, evidence provenance, qualified findings, impact, review-only resolution, and read-only post-resolution verification. |
| 22 | Approved incident recovery | Completed | Signed scope and role denials, immutable approval, four real domain actions, replay safety, incident verification, live Gemini proposals and the Edge recovery workflow passed local acceptance. |
| 23 | Production operations | Completed | The V79 checks verified startup ownership, readiness, managed shutdown, worker draining, instance diagnostics, evidence-based alerts, retention preview, read-only AI tools, mixed workload, credential handling and isolated backup and restore. The runbook records production limits. |
| 24 | CI/CD and deployment | Partial | CI, container security, GHCR delivery, the public reviewer and single-stack checks passed. The 19 December observation found no new owner sign-in to verify unattended startup. [Open Windows check](docs/deployment.md#verify-a-real-windows-sign-in) |

## Repository Structure

```text
WarehouseOS/
├── .gitattributes, .gitignore, AGENTS.md
├── DEVELOPMENT_STATUS.md, README.md
├── backend/
│   ├── .mvn/wrapper/maven-wrapper.properties
│   ├── mvnw, mvnw.cmd, pom.xml
│   └── src/
│       ├── main/java/com/warehouseos/
│       │   ├── WarehouseOsApplication.java
│       │   ├── tenant/       tenant and company catalog
│       │   ├── facility/     warehouse, zone, and location catalog
│       │   ├── foundation/   catalog DTOs, mutations, paging, validation, and errors
│       │   ├── iam/          security, identities, grant enforcement, and warehouse choices
│       │   ├── audit/        correlation, transactional writes, and history reads
│       │   ├── master/       item, partner, warehouse settings, and data quality
│       │   ├── inbound/      policies, planning, receiving, quality and putaway
│       │   ├── inventory/    stock ledger, availability, operations, counting and reconciliation
│       │   ├── outbound/     scoped demand, intake, lifecycle, policy, eligibility and diagnostics
│       │   ├── wave/         templates, membership, allocation preview, release and monitoring
│       │   ├── execution/    task claims, replenishment, picking, packing, labels and staging
│       │   ├── shipping/     shipment and load planning, RF loading, confirmation, yard and dispatch
│       │   ├── operations/   scheduler, host and alert monitoring, integration and deliveries
│       │   ├── copilot/      scoped gateway, tool registry, chat and knowledge retrieval
│       │   ├── support/      incidents, investigation plans, evidence and verification
│       │   ├── recovery/     recovery policies, immutable approvals, execution and verification
│       │   ├── prediction/   scoped history, model lifecycle, risks and optimization
│       │   └── automation/   controller registry, simulator transport and durable evidence
│       ├── main/resources/  profile configuration and db/migration (V1–V79)
│       └── test/java/com/warehouseos/
│           ├── CatalogPolicyPostgresTest.java, EnterpriseFoundationTest.java
│           ├── HealthEndpointTest.java, LocalPostgresTest.java, PostgresTestDatabase.java
│           ├── MasterMigrationUpgradeTest.java, InboundAcceptanceTest.java
│           └── iam/JwtClaimsTest.java
├── frontend/
│   ├── src/                 operational workspaces, Copilot, Support and Recovery Control Center
│   ├── e2e/foundation.spec.mjs
│   └── package manifests, Vite, TypeScript, and Playwright configuration
├── database/                local PostgreSQL, identity bootstrap, test fixture cleanup
├── docs/                    architecture, API references, OpenAPI, metadata, progress
├── ai-engine/               FastAPI intent service, pinned dependencies and Pytest fixtures
└── infrastructure/
    ├── README.md
    └── keycloak/warehouseos-realm.json
```

Generated and local directories are excluded from source control. Ignore checks covered the PostgreSQL cluster and runtime credential, Keycloak state, `.env`, build outputs, dependencies, and test results. The baseline commit also passed a targeted check for common credential patterns and sensitive file paths.

## Database and Migrations

| Schema | Tables or status |
| --- | --- |
| `tenant` | `tenant_master`, `company_master`. Company codes are unique within their owning tenant. |
| `facility` | `warehouse_master`, `warehouse_zone`, `location_master`. Foreign keys and scoped uniqueness remain. A composite key binds a location to its zone and warehouse. |
| `iam` | `user_profile`, `role_master`, `permission_master`, `user_role`, `role_permission`, `user_tenant`, `user_warehouse`, `service_account`. |
| `audit` | `audit_event`, `entity_change`, `security_event`. |
| `master` | `item_master`, `item_category`, `item_uom`, `item_packaging`, `item_dimension`, `item_barcode`, `item_warehouse`, `item_storage_rule`, `supplier_master`, `customer_master`, `store_master`, `carrier_master`, `address_master`, `route_master`, `reason_code`. |
| `config` | `operating_warehouse`, `receiving_policy`, `location_profile`, `outbound_policy` and its effective projection. |
| `inbound` | PO and ASN headers, lines, schedules and containers, appointments, shipments, receipts, receipt exceptions and confirmations, and the diagnostic fact view. |
| `inventory` | Shared balances, transactions, LPNs, lots, serials, inventory policies and status definitions. Reservations and demand references, hold and reservation history, adjustments, movements and transfer drafts, count plans and physical sessions, snapshots and reconciliation. Position, aging, expiry and diagnostic views. |
| `outbound` | 19 tables for orders, lines, type, priority, service level, address and route snapshots, history, holds, exceptions, fulfillment and execution commitments, splits, cancellations, backorders, eligibility and import evidence. V27 defines the diagnostic view. |
| `wave` | Templates, rules, release policies, pick faces, headers, membership, plan revisions, allocation requests and candidates, committed results, shortages, replenishment requirements, releases and attempts, pick detail, status history, exceptions and diagnostic view. |
| `replenishment` | Reservation-backed transfer requests, destination capacity reservations and confirmation evidence. |
| `picking` | Order totes, RF confirmations, short-pick tickets, resolution history, reversals, and net allocation and confirmation views. |
| `packing` | Stations and sessions, carton types and item rules, cartonization plans and candidates, carton contents and reversals, exceptions and lifecycle, labels, staging assignments and confirmations. |
| `shipping` | Versioned policy, shipments, carton membership, shipment lines, exceptions, shipment and tracking history, confirmation, line-level deduction proof, failed attempts and diagnostics. |
| `loading` | Load and shipment membership, carton assignments, RF scan evidence, verification and findings, trailer closure and reopening. |
| `yard` | Trailer equipment, scoped gates, visits, gate transactions, history and seals. Uses the shared inbound dock appointment table. |
| `transport` | Revisioned internal shipping documents and gate dispatch evidence. |
| `scheduler` | Job groups, definitions, schedules, dependencies, maintenance, hosts, leased executions and attempts. |
| `monitoring` | Health definitions and results, alerts and history, current and archived structured logs, and scoped diagnostic findings. |
| `integration` | Systems and endpoint references, interface and transformation revisions, original and masked messages, attempts, validation details and replay history. |
| `ai` | Scoped owner conversations, request context, messages, prompt and model revisions, tool executions, response evidence, review-only proposals, feedback, usage and evaluation metadata. |
| `knowledge` | Scoped documents with revisions, full-text chunks, reserved embedding metadata and Copilot retrieval history. |
| `quality` | Inspection requests and immutable results. |
| `putaway`, `task` | Putaway strategies, rules, requests, assignments and confirmations. Shared work tasks, history, worker groups, dependencies, execution locations and scoped execution diagnostics. |
| `event` | Durable outbox, scoped idempotency keys, subscriptions, leased delivery records, attempt and acknowledgement history and checkpoints. |
| `warehouseos_meta` | `flyway_schema_history`. |

- [V1](backend/src/main/resources/db/migration/V1__create_foundation_schemas.sql) creates tenant and facility schemas. [V2](backend/src/main/resources/db/migration/V2__create_enterprise_catalog.sql) adds the first catalog and reserved schemas. Both files are unchanged from the baseline.
- [V3](backend/src/main/resources/db/migration/V3__identity_and_scoped_roles.sql) adds IAM, scoped foreign keys, built-in roles, and permission vocabulary for the catalog and future WMS/AI modules.
- [V4](backend/src/main/resources/db/migration/V4__audit_and_catalog_revisions.sql) adds audit tables and catalog revisions. [V5](backend/src/main/resources/db/migration/V5__runtime_privileges.sql) separates Flyway owner privileges from runtime table grants.
- [V6](backend/src/main/resources/db/migration/V6__item_master_and_categories.sql), [V7](backend/src/main/resources/db/migration/V7__item_units_packaging_dimensions_barcodes.sql), and [V8](backend/src/main/resources/db/migration/V8__warehouse_item_settings.sql) add item, packaging, and warehouse settings. [V9](backend/src/main/resources/db/migration/V9__trading_partners_addresses_routes.sql) adds trading partners, addresses, and routes. [V10](backend/src/main/resources/db/migration/V10__master_reason_codes.sql) adds reason codes and an audit history index. V1–V5 are unchanged from Phase 4.
- The dedicated V2 upgrade test applied V3–V10 and validated checksums, preserved seeded catalog rows, and confirmed all 15 master tables. The acceptance system runs on `warehouse_os_test`. The normal development database receives the migrations on its next local-profile startup with migration credentials.
- V11–V17 add receiving policies and foundational inventory, PO/ASN planning, docks and shipments, receipt transactions, quality inspections, directed putaway, and diagnostic facts. The disposable database upgrade from V2 through V17 retained the seeded catalog and validated migration checksums.
- V18–V24 add the shared ledger, reservation engine, approvals and holds, movement requests, count locks, snapshot reconciliation, aging and diagnostics. The disposable V2–V24 upgrade preserved seeded catalog rows and validated migration checksums. See the [Inventory data dictionary](docs/inventory.md).
- V25 adds scoped demand and import tables. V26 adds immutable outbound policies. V27 adds deterministic diagnostics and confirmation indexes. See the [Outbound data dictionary](docs/outbound.md).
- V28 adds wave and allocation relations and IAM vocabulary. V29 adds wave ownership to central reservations, scoped outbound counter operations and release backorder references. V30 adds deterministic diagnostic findings. See the [Wave data dictionary](docs/waves.md#data-dictionary).
- V31–V34 add scoped task execution, reservation-backed replenishment, physical picks and short-pick recovery. V35–V38 add packing, internal labels, staging, diagnostics and controlled pick reversals. See the [Execution data dictionary](docs/execution.md#data-dictionary).
- V39–V45 add shipping, loading, yard and transport, RF dock work, protected shipment confirmation, internal documents, evidence projections, scoped carton locations and cumulative fulfillment reconciliation. See the [Shipping data dictionary](docs/shipping.md#data-dictionary).
- V46–V51 add the durable scheduler, integration and monitoring records, delivery extensions on the existing outbox, narrow service-account provisioning, log archival and scoped diagnostics. See the [operations data dictionary](docs/operations.md#data-dictionary).
- V52–V54 add Copilot and Knowledge Center, seed the 18 registry tools, and restrict retained message and evidence edits to scoped erasure. See the [Copilot data dictionary](docs/copilot.md#data-dictionary).
- V55–V58 add the workbench approval ledger, restricted diagnostic projections, per-connection scope leases, approved metadata and template catalogs, proposal and interpretation evidence, and a scope record linked to the facility catalog. [SQL Workbench contract](docs/workbench.md)
- V59–V62 add scoped incident records, bounded investigation revisions and steps, evidence links, assessments, verification reports, and versioned support publications. V61 registers four Copilot reads and V62 adds bounded evidence redaction. [Support contract](docs/support.md)
- V63 adds the recovery action registry, scoped policies and requests, typed plan steps, approvals, attempts, receipts, verification and append-only history. V64 registers the two read-only Recovery Copilot tools. [Recovery contract](docs/recovery.md)
- V65–V67 add scoped historical snapshots, algorithm definitions, model candidates and state history, evaluations, predictions, forecast points, labor scenarios, feedback, observation telemetry, incident evidence and seven Copilot read tools. [Intelligence contract](docs/intelligence.md)
- V68–V70 add scoped controllers, stations, mapped addresses, versioned adapter policies, session and heartbeat evidence, durable commands, handoffs, acknowledgements, PTL application receipts, print requests, routing, diagnostics, five Copilot reads and the automation scheduler handler. [Automation contract](docs/automation.md)
- V71 grants global access to the protected instance diagnostics. V72 adds the scoped replenishment diagnostics view and switches the approved template to it. Both were applied on isolated PostgreSQL. [Production operations](docs/production-operations.md)
- V73 adds typed append-only configuration targets and revisions with scoped IAM grants. A seeded V2–V73 upgrade preserved its catalog in an isolated database. [Enterprise Administration](docs/enterprise-administration.md)
- V74 isolates the missing pick task query in a leased view and retargets the approved Workbench template and Support lookup. The seeded V2–V74 upgrade and Workbench coverage passed. [Production operations](docs/production-operations.md)
- V75 registers four signed, audited read-only Copilot tools for configuration, policy, maintenance and instance health. The seeded V2–V75 upgrade passed in an isolated database. [Copilot](docs/copilot.md)
- V76 adds `config.policy_draft` with scoped draft storage, guarded state transitions and audit through the existing log. The Admin API supports listing, inspection, creation, validation, activation and retirement for shipping and outbound drafts. The seeded V2–V76 upgrade passed in an isolated database. [Enterprise Administration](docs/enterprise-administration.md)
- V77 extends `config.policy_draft` to receiving and inventory. The same scoped Admin endpoints publish through the original domain services. The seeded V2–V77 upgrade and native receipt and adjustment protections passed on isolated PostgreSQL. [Enterprise Administration](docs/enterprise-administration.md)
- V78 adds an immutable policy code to allocation and wave release drafts. Each code uses its own native revision and its active planning references. Replenishment policy history reads those same wave release revisions. The seeded isolated V2–V78 upgrade passed. [Enterprise Administration](docs/enterprise-administration.md)
- V79 adds scoped putaway, pick-location and automation timing drafts. Putaway publications have an immutable warehouse revision. The seeded isolated V2–V79 migration passed. [Enterprise Administration](docs/enterprise-administration.md)

## REST APIs and Frontend

`GET /api/v1/operations/instance` returns protected aggregate instance diagnostics in the local profile. `GET /api/v1/console/tenants/{tenant}/warehouses/{warehouse}/retention-preview` reports the next scoped archive batch. The signed Java acceptance tests verify both endpoints. The new reads await Enterprise Administration frontend integration. [Production operations APIs](docs/production-operations.md)

The [Copilot API](docs/copilot.md#api-and-permissions) covers scoped warehouse choice, owner conversations, chat and feedback, registered tools, model policy, audit, retention and knowledge publication and retrieval. The React sidebar and Knowledge Center use these endpoints directly.

The [SQL Workbench API](docs/workbench.md#api) covers approved metadata, templates, saved SQL, proposal, validation, explicit execution and export, cancellation, owner history, feedback and authorized result interpretation. Scope and the relevant domain grant apply to each projection.

The [AI Support Engineer API](docs/support.md#api-and-navigation) covers incident classification, triage, comments, bounded investigation progression, evidence, verification, publications, retention and feedback. React uses the signed API and presents review-only resolutions.

The 25 existing catalog method-and-path combinations remain in [the catalog API](docs/enterprise-foundation.md). New `PUT` requests require `If-Match`. Missing conditions return `428` and stale revisions return `412`. Anonymous catalog, IAM, and audit routes returned `401`. Health stays public.

The [identity and audit API reference](docs/identity-and-audit.md#api) lists session and warehouse choices, user and role management, grant operations, permission vocabulary, and audit reads. Direct PostgreSQL tests and real signed-token tests verified access rules, disable/re-enable, live grant revocation, and correlated audit records.

The [master data API](docs/master-data.md) and [OpenAPI](docs/master-data.openapi.yaml) cover 15 master record collections, scoped pickers, deterministic item quality, and item history filters. Tenant and warehouse IDs are validated before querying records. Integration tests verified revision checks, duplicate keys, lifecycle transitions, and audit snapshots.

The [Inbound API and data dictionary](docs/inbound.md) cover the warehouse scope, PO/ASN imports, dock scheduling, RF receipt scans, stock and quality history, putaway tasks, operating setup and deterministic diagnostics. Mutating routes require the corresponding operation grant, and applicable actions require an idempotency key or current revision.

The [Inventory API and event contract](docs/inventory.md) document the warehouse-scoped ledger and stock projections, operations, CSV and JSON imports, approval gates, aging and expiry, and fixed diagnostic queries. Signed-token tests verified stock rules, workflow state transitions, concurrent writes and scope denial.

The [Outbound API and event contract](docs/outbound.md) cover intake, import attempts and errors, conditional demand operations, policy, eligibility preview and diagnostic facts. Planner filters and order detail links have stable URL parameters.

The [Wave API and event contract](docs/waves.md#rest-and-navigation) cover scoped planning configuration, selected demand, allocation evidence, release, cancellation, monitoring and diagnostics. Release uses its own permission and requires explicit confirmation, current revision, plan version and an idempotency key.

The [Execution API and event contract](docs/execution.md#rest-and-navigation) cover task assignments and claims, replenishment dependencies, RF picks, exceptions and reversals, cartonization, packing, labels and staging. Execution mutations use scoped operation grants, revisions and replay protection where applicable.

The [Shipping API and event contract](docs/shipping.md#rest-api-and-navigation) cover staged shipments, load planning, trailer and dock, RF scans, verification, closure, stock deduction, documents, dispatch and scoped diagnostics. Confirmation requires a separate permission, explicit authorization, a current revision and an idempotency key.

The [Console and Integrator API](docs/operations.md#rest-and-navigation) covers scheduled and manual execution, health, alerts, external systems, interface revisions, signed intake, masked payloads and outbox monitoring. Manual recovery requires a current revision, an authorized action and a reason.

| Frontend area | Current integration |
| --- | --- |
| Tenants, companies, warehouses, zones, locations | Verified authenticated navigation, create/edit/delete, validation feedback, pagination, and conditional saves. |
| Login and logout | Edge completed PKCE login and refresh. Logout protected routes and Keycloak rejected the old refresh token. |
| Warehouse selection | Edge opened a warehouse-filtered catalog. The viewer saw the assigned warehouse only and could not open another warehouse's URL. |
| Users, roles, permissions | Edge bound and edited a Keycloak subject, created a scoped custom role, edited permissions, and granted a warehouse role. Disable and revocation were verified through the signed-token HTTP suite. |
| Audit history | Edge read the correlated role update and its before/after values, and opened the security history. |
| Master data | Item, category, partner, route, address and reason-code pages use live APIs. Edge verified item and category maintenance, units, packaging, dimensions, barcodes, warehouse settings, supplier and reason-code creation, quality findings, and item audit history. The viewer had no tenant-wide master or write actions. |
| Inbound and foundational inventory | Protected pages use live APIs. Edge completed PO creation, RF receiving, completion, inspection, directed putaway and stock history. The viewer was restricted to its assigned warehouse and read-only actions. |
| Enterprise Inventory | All 16 sections use live, warehouse-scoped APIs and server-side pagination. Edge verified a scoped read-only viewer, RF movement and blind counting, transaction detail and audit navigation, local snapshot capture and CSV discrepancy investigation. |
| Enterprise Outbound | Twelve primary pages use live scoped APIs. Edge verified manual intake, validation, hold/release, filtered planner selection and evaluation, stable order details, import error review, and restricted warehouse and write access. |
| Enterprise Waves | Twelve primary pages use live scoped APIs. Edge reached the planner using its stable navigation ID, filtered real demand, planned a wave, checked the selected location, released and inspected ready work, safely cancelled it, and removed separately selected line demand. A scoped viewer could browse and could not create waves or open an unassigned warehouse. |
| Enterprise Execution | Sixteen primary pages use live scoped APIs. Edge confirmed RF scans, session and carton management, a printable label preview and staged fulfillment totals. The scoped viewer lacked label generation and unassigned warehouse access. |
| Enterprise Shipping | Sixteen primary pages use live scoped APIs. Edge verified gate editing, the shipment and load planners, scanner focus and loading, verification, closure, explicit shipment confirmation, internal documents, dispatch, diagnostics and read-only viewer controls. |
| Console | Eleven primary pages use live job, scheduling, host, maintenance, alerting, health and log APIs. Edge created and ran a local health job, checked its database result and located its structured log. Viewer write controls remain scoped. |
| Integrator | Thirteen primary pages use live external-system, interface, transaction, payload, replay and delivery APIs. Edge registered a controlled external system, verified the real shipment delivery, and confirmed that a reader could not view payloads. |
| SQL Workbench and Database Explorer | Two scoped routes use the live workbench APIs. Edge ran explicit validation and execution against live shipment evidence, rejected locking SQL, saved a query, downloaded bounded CSV and opened approved relationship and column metadata. |
| AI Support Engineer | The incident list, creation, timeline, plan, evidence, review-only report and publication workspace use scoped signed APIs. The authenticated scenario investigated a real synthetic shipment while preserving its confirmed state. |
| Recovery Control Center | Scoped live APIs provide the request list, pending reviews, evidence-backed drafts, approvals, explicitly confirmed execution, attempts and after evidence. Registered Copilot calls read requirement and status projections. |
| AI Intelligence | Warehouse-scoped live APIs provide historical capture, forecast evaluation, inventory, wave and shipment assessment, anomaly evidence, labor scenarios, model decisions, monitoring and incident linkage. |
| Automation Console | Lazy-loaded workspace uses signed warehouse routes under `/api/v1/automation/tenants/{tenant}/warehouses/{warehouse}`. Registry, connections, heartbeat history, commands, evidence, exceptions, routing, printing and PTL operator actions use live APIs. The authenticated Edge journey exercised scoped selection, registry, delivery, acknowledgement and operator confirmation through the existing picking service. |

## Automated Verification

| Check | Actual outcome |
| --- | --- |
| Phase 3 baseline re-run before commit | Maven packaged successfully, 8 backend tests and 2 Edge browser tests passed, and the frontend production build passed. |
| Phase 4 `.\mvnw.cmd verify` with PostgreSQL and real Keycloak tokens | Build passed. **18 passed, 0 skipped, 0 failed**. Passed standalone health (3), PostgreSQL HTTP/migration/privileges (3), database-backed policy and IAM (3), JWT claim rules (1), and signed-token HTTP acceptance (8). |
| Runtime-only packaged backend | Started on the migrated test database with Flyway disabled and the migration credential variables removed. Health returned `UP` and an anonymous catalog request returned `401`. |
| Keycloak discovery and JWKS | **Passed**. Keycloak 26.8.2 ran on Java 21 at `127.0.0.1:8180` with a 512 MB heap cap. The official ZIP's SHA-256 matched the release digest. The WarehouseOS realm and isolated fixtures returned the expected OIDC metadata and RSA signing keys. |
| Phase 4 `npm.cmd run build` | **Passed**. TypeScript and Vite bundled the protected client. |
| Phase 4 `npm.cmd run test:e2e` | **4 passed, 0 skipped, 0 failed, 0 flaky** on Edge with one worker. Included PKCE login, refresh, logout, protected routes, catalog workflows, warehouse filtering, IAM management, and audit history. |
| Phase 5 `.\mvnw.cmd verify` | **24 passed, 0 skipped, 0 failed** on Java 21 and PostgreSQL 18.4 with live Keycloak 26.8.2. Includes 13 signed-token HTTP tests, nine existing health/policy/PostgreSQL tests, one JWT claim test, and the V2 migration upgrade. |
| Phase 5 `npm.cmd run build` | **Passed**. TypeScript type-checking and the Vite production build completed. |
| Phase 5 `npm.cmd run test:e2e` | **5 passed, 0 skipped, 0 failed, 0 flaky** on Edge with one worker. |
| Phase 6 `.\mvnw.cmd verify` | **32 passed, 0 skipped, 0 failed** with Java 21, PostgreSQL 18.4 and live Keycloak 26.8.2. Eight signed-token inbound acceptance tests cover policy, planning, dock, receiving, quality, putaway and diagnostics. The isolated V2–V17 upgrade retained the fixture catalog. |
| Phase 6 `npm.cmd run build` | **Passed**. TypeScript and Vite built the inbound client. |
| Phase 6 `npm.cmd run test:e2e` | **6 passed, 0 skipped, 0 failed, 0 flaky** in Edge. Covered prior milestones and a browser-driven receipt-to-storage workflow with audit verification. |
| Phase 7 `.\mvnw.cmd verify` | **39 passed, 0 skipped, 0 failed** on isolated PostgreSQL with Keycloak-issued tokens. Includes the V2–V24 upgrade and scoped inventory diagnostic checks. |
| Phase 7 `npm.cmd run build` | **Passed**. TypeScript and Vite bundled the Inventory client. |
| Phase 7 `npm.cmd run test:e2e` | **6 passed, 0 skipped, 0 failed, 0 flaky** in authenticated Edge. Prior workflows and the Phase 7 receipt-to-movement, count and reconciliation flow passed. |
| Phase 7 diagnostic SQL templates | **Passed**. All three bounded read-only templates executed on isolated PostgreSQL as the runtime role. Signed-token integration tests verified returned facts for injected inconsistency and missing outbox evidence. |
| Phase 8 `.\mvnw.cmd verify` | **47 passed, 0 skipped, 0 failed** with signed Keycloak tokens and isolated PostgreSQL. Includes all seven order types, warehouse-local eligibility, shelf-life coverage, transaction rollback, the disposable V2–V27 upgrade and deterministic diagnoses. |
| Phase 8 `npm.cmd run build` | **Passed**. TypeScript and Vite bundled the Outbound client. |
| Phase 8 `npm.cmd run test:e2e -- --timeout=180000` | **7 passed, 0 skipped, 0 failed, 0 flaky** in the final authenticated Edge run. |
| Phase 8 diagnostic SQL templates | **Passed**. All three bounded templates ran on isolated PostgreSQL as the runtime role. The signed-token suite verified all 11 diagnostic codes against scoped fixtures. |
| Phase 9 `.\mvnw.cmd verify` | **56 passed, 0 skipped, 0 failed** with live Keycloak and PostgreSQL 18.4. Includes the isolated V2–V30 upgrade with preserved seed data. |
| Phase 9 `npm.cmd run build` | **Passed**. TypeScript and Vite built the Waves client. |
| Phase 9 `npm.cmd run test:e2e -- --timeout=180000` | **7 passed, 0 skipped, 0 failed, 0 flaky** in the final authenticated Edge run with one worker. |
| Phase 9 diagnostic SQL | **Passed**. Both bounded statements ran as the runtime role. Planning evidence included a real shortage and candidates rejected for lot mismatch and shelf life. |
| Phase 10 `.\mvnw.cmd verify` | **62 passed, 0 skipped, 0 failed** with live Keycloak and PostgreSQL 18.4. Includes the isolated V2–V38 upgrade and diagnostics that detected a deliberately missing staging event. |
| Phase 10 `npm.cmd run build` | **Passed**. TypeScript and Vite built the Execution workspace. |
| Phase 10 `npm.cmd run test:e2e -- --timeout=180000` | **7 passed, 0 skipped, 0 failed, 0 flaky** in authenticated Edge with one worker. The execution scenario started at receipt and finished with staged on-hand stock. |
| Phase 10 diagnostic SQL | **Passed**. Both bounded read-only queries ran as the runtime role. The final staged browser wave reconciled to one on-hand unit, one each allocated, picked, packed and staged, and four correlated outbox event types. |
| Phase 11 `.\mvnw.cmd verify` | **62 passed, 0 skipped, 0 failed** with Java 21, PostgreSQL 18.4 and live Keycloak 26.8.2. Includes concurrent shipping commands, rollback, and the seeded V2–V45 upgrade. |
| Phase 11 `npm.cmd run build` | **Passed**. TypeScript and Vite built the Shipping workspace. |
| Phase 11 `npm.cmd run test:e2e -- --timeout=180000` | **7 passed, 0 skipped, 0 failed, 0 flaky** in authenticated Edge with one worker. Receipt-to-dispatch confirmed on-hand was one unit through loading and zero after shipment confirmation and dispatch. |
| Phase 11 `docs/shipping-diagnostics.sql` | **Passed**. Both bounded queries ran under the PostgreSQL runtime role. The browser shipment reconciled to one shipped unit, one ledger delta of −1, a completed wave, a dispatched load and a matching outbox event. |
| Phase 12 `.\mvnw.cmd verify` | **67 passed, 0 skipped, 0 failures** with Java 21, PostgreSQL 18.4 and live Keycloak 26.8.2. Includes signed machine identities, console concurrency and recovery, delivery ACK handling, the full previous regression and seeded V2–V51 upgrade. |
| Phase 12 `npm.cmd run build` | **Passed**. TypeScript and Vite built Console and Integrator. |
| Phase 12 `npm.cmd run test:e2e -- --timeout=180000` | **8 passed, 0 skipped, 0 failed, 0 flaky**. The single Edge worker exercised the local scheduler and a loopback receiver. Shipment delivery kept physical inventory unchanged. |
| Phase 12 `docs/operations-diagnostics.sql` | **Passed**. Three bounded runtime-role queries returned scoped findings and correlated delivery evidence. The verified shipment had one confirmed delivery attempt, an exact acknowledgement and checkpoint, and a single −1 stock delta. |
| Phase 13 `& .\.venv\Scripts\python.exe -m pytest -q` in `ai-engine` | **32 passed, 0 skipped, 0 failed**. Includes structured local routing and simulated provider responses. Pytest reported one Starlette/AnyIO deprecation warning. |
| Phase 13 `& .\.venv\Scripts\python.exe -m pip check` in `ai-engine` | **Passed**. No broken requirements. |
| Phase 13 targeted `.\mvnw.cmd verify` | **5 passed, 0 skipped, 0 failed**. Four plan, navigation and projection tests plus a signed Copilot acceptance test against the real loopback engine and isolated PostgreSQL. |
| Phase 13 full `.\mvnw.cmd verify` | **72 passed, 0 skipped, 0 failed** and Maven packaging succeeded. Java 21, PostgreSQL 18.4, live Keycloak 26.8.2, the signed gateway, all prior JVM scenarios and the seeded V2–V54 upgrade passed. The test checked blocked external classification, missing provider configuration and review permissions independently of tool access. |
| Phase 13 `npm run build` | **Passed**. TypeScript and Vite built the Copilot sidebar and Knowledge Center. |
| Phase 13 `npm.cmd run test:e2e -- --timeout=180000` and focused rerun with `--grep 'receives, allocates'` | **8 scenarios verified across runs**. The two full runs each passed seven scenarios and isolated a selector error in the extended shipping case. The final focused run passed that case with both corrected selectors and completed the existing real delivery checks. |
| Phase 13 scoped PostgreSQL evidence | **Passed**. A read-only query tied the browser's proposed cancellation to a confirmed shipment and one correlation ID. It also found one published SOP, one rating and one erased conversation in the same warehouse. |
| Master API specification | OpenAPI YAML parsed successfully. All 34 path definitions and internal references resolved. |

The direct service tests use real PostgreSQL with rolled-back fixtures. Signed-token HTTP fixtures came from Keycloak authorization-code exchanges with PKCE. The API rejected anonymous, malformed, tampered, expired, wrong-audience, and wrong-issuer tokens. A final read-only check found zero acceptance catalog tenants in the test database and confirmed migration versions V1–V5 there and V1–V2 in the unchanged development database.

Phase 5 cleanup confirmed zero acceptance tenants and V1–V10 in the test database. The development database stayed at V2. The verification processes for PostgreSQL, Keycloak, Spring Boot, and Vite were stopped.

Phase 6 cleanup confirmed zero acceptance tenants in the isolated catalog and V1–V17 in its migration history. A read-only check found the development database at V2. The verification processes were stopped. The final acceptance run used a longer lifetime for the dedicated signed-token fixtures after a Windows clock jump. The expired-token check used its short-lived Keycloak client.

Phase 7 acceptance used Java 21, PostgreSQL 18.4, Keycloak 26.8.2, and one Edge worker. Cleanup confirmed zero browser fixture tenants and V24 on the test database. The read-only check confirmed that the development database still had only V1 and V2. Phase 6 migrations V1–V17 retain their original files and checksums. Keycloak, PostgreSQL, Vite and the packaged verification backend were stopped.

Phase 8 acceptance used the same local stack and one Edge worker. The first Edge run passed the outbound workflow and found a pre-existing IAM test assumption about role pagination. The catalog test timed out during a logged host pause. The rerun followed the role pager and allowed a longer local browser timeout. Cleanup found zero browser fixture tenants or inbound acceptance tenant leftovers and V27 on the test database. A read-only check found V1–V2 on the development database. V1–V24 have no source changes. The verification services were stopped.

Phase 9 used Java 21, PostgreSQL 18.4 and live Keycloak 26.8.2. Intermediate runs found a packaging fixture teardown dependency, an eight-hour host clock jump that expired browser fixture tokens, and an ambiguous Wave Details heading locator. The final runs used corrected fixture cleanup, fresh tokens and the exact heading. Cleanup confirmed zero acceptance tenants and V30 on the test database. A read-only check confirmed V1–V2 on the development database. The verification services were stopped.

A read-only check of the browser release linked the wave, allocation, task and inventory reservation events to the same release correlation as four audit entity types. The pick and its reservation were cancelled and the physical stock position retained its original quantity.

Phase 10 ran on Java 21, PostgreSQL 18.4 and live Keycloak 26.8.2. An intermediate run found an unrelated putaway event in the task assertion and another caught a V35 constraint syntax error before migration application. The final suite passed after correcting both. V1–V30 match the Phase 9 commit. Cleanup confirmed zero acceptance tenants, V38 on the test database, and V1–V2 on the development database through a read-only check. Verification services were stopped.

Phase 11 verification ran on 2026-11-28 IST. Maven used the cached repository offline and a 384 MB test JVM heap. An intermediate run expired its fixture tokens during a workstation clock jump. Live verification exposed the old carton location constraint, which V44 corrected, and an Edge gate assertion was updated to match the API's string revision format. The complete reruns passed. Cleanup scripts removed all acceptance tenants from `warehouse_os_test`. A read-only check confirmed V45 in that database and V1–V2 in `warehouse_os`. PostgreSQL, Keycloak and Vite verification listeners stopped.

Phase 12 verification ran on 2026-11-28 IST. Maven used the cached repository offline with a 384 MB JVM heap. Intermediate fixture runs exposed required master-data fields and cross-scope denial audit links to disposable service identities. Corrected fixtures passed the final suite. The controlled HTTP receivers accepted only local test traffic. Cleanup confirmed zero acceptance tenants, V51 in `warehouse_os_test` and V1–V2 in `warehouse_os` using a read-only check. Test Spring Boot, Vite, PostgreSQL, Keycloak and receiver processes stopped.

Phase 13 verification ran on 2026-11-28 IST. An initial signed test found optional chat flags rejected at JSON binding. The updated request type passed the focused and full suites. Edge exposed two ambiguous select locators, which were corrected and verified in the targeted rerun. Cleanup found zero acceptance tenant fixtures, V54 in `warehouse_os_test` and only V1–V2 in `warehouse_os` using read-only queries. Verification processes stopped. The authorized Gemini sandbox key was unavailable and the external provider stayed disabled in the live service tests.

### Phase 13 provider review before sandbox configuration

On 2026-11-28 IST, the adapter review verified that provider configuration lives in the Python process, the request uses an HTTPS credential header and fixed labels, remote tracing is disabled, and only bounded error codes and metadata reach the gateway. The synthetic acceptance runner and the signed gateway fixture's optional live branch are implemented. The staging checks exclude credential, cache and local environment files.

| Check | Actual outcome |
| --- | --- |
| `& .\.venv\Scripts\python.exe -m pytest -q` in `ai-engine` | **50 passed, 0 skipped, 0 failed**. The nine acceptance scenarios use a synthetic HTTP fixture. Provider rejection, schema errors, label substitution and attempted scope fields also passed. One Starlette/AnyIO deprecation warning remains. |
| Focused `.\mvnw.cmd verify` with `CopilotContractTest,ConsoleAcceptanceTest#verifiesCopilotAgainstLiveWarehouseServicesAndSignedOperators` | **5 passed, 0 skipped, 0 failed** with live Keycloak and isolated PostgreSQL. Covered allowlist and scope, denied tool reads, restricted proposals and the provider-unconfigured path. Maven packaging passed. |
| `npm.cmd run test:e2e -- --timeout=180000 --grep 'receives, allocates'` | **1 passed** in authenticated Edge with provider calls disabled. Verified the receipt-through-dispatch flow and the Copilot sidebar, evidence, proposal and Knowledge Center workflow. |
| `npm.cmd run build` and Python `pip check` | **Passed**. Frontend production artifacts built and Python dependencies resolved consistently. |
| `& .\.venv\Scripts\python.exe -m warehouse_copilot.provider_acceptance` in `ai-engine` | **Blocked before sending any provider requests**. Exit 2 reported `WAREHOUSE_COPILOT_GEMINI_KEY` missing. The key was absent from the process, Windows user environment and the designated user-local encrypted configuration path. |
| Real provider, observed model and latency | **Unavailable**. Gemini with `gemini-3.1-flash-lite` is the planned smoke configuration. No response, observed model identifier or provider latency was recorded. |

Read-only checks confirmed V54 and zero acceptance tenant fixtures in `warehouse_os_test` and V1–V2 in the development database. Verification services stopped.

### Phase 13 live provider acceptance

On 2026-11-28 IST, the authorized Windows-encrypted sandbox key was loaded for the Python process. The authenticated Gemini Models API returned HTTP 200 for `gemini-3.1-flash-lite` and advertised `generateContent`. The final model lookup took 3,290 ms. The smoke command `& .\.venv\Scripts\python.exe -m warehouse_copilot.provider_acceptance` exited 0 after seven successful live classifications and two local decisions. All input scenarios were synthetic. Timings include the local planner and provider round trip where applicable and exclude the pause between requests.

| Synthetic scenario | Verified result | Elapsed |
| --- | --- | ---: |
| Wave Planner | Gemini `NAVIGATE` | 5,871 ms |
| Inventory position | Gemini `LOOKUP/INVENTORY_POSITIONS` | 1,003 ms |
| Failed jobs | Gemini `LOOKUP/FAILED_JOBS` | 3,010 ms |
| Shipment status | Gemini `LOOKUP/SHIPMENTS` | 1,092 ms |
| Integration investigation | Gemini `LOOKUP/INTEGRATION_TRANSACTIONS` | 1,405 ms |
| Knowledge retrieval | Gemini `KNOWLEDGE/KNOWLEDGE_SEARCH` | 1,369 ms |
| Review-only proposal | Gemini `PROPOSAL/JOB_EXECUTIONS` | 1,360 ms |
| Ambiguous request | Local `CLARIFY` | 4 ms |
| Unauthorized operation request | Local `REFUSE` | 7 ms |

| Applicable regression | Actual outcome |
| --- | --- |
| `& .\.venv\Scripts\python.exe -m pytest -q` and `pip check` in `ai-engine` | **51 passed, 0 skipped, 0 failed**, including malformed output, label substitution, provider rejection, safe timeout, and continuation of the scenario matrix after a failed turn. Dependencies checked successfully. One Starlette/AnyIO deprecation warning remains. |
| Focused `.\mvnw.cmd verify` with `CopilotContractTest,ConsoleAcceptanceTest#verifiesCopilotAgainstLiveWarehouseServicesAndSignedOperators` | **5 passed, 0 skipped, 0 failed** with live Gemini, Keycloak and isolated PostgreSQL. Verified audited provider metadata, registered navigation, cross-tenant and cross-warehouse denials, denied tool evidence, and action permission enforcement. Maven packaging passed. |
| `npm.cmd run test:e2e -- --timeout=180000 --grep 'receives, allocates'` | **1 passed** in authenticated Edge with live Gemini opt-in. Verified the review-only proposal, unchanged planned shipment during review, manual dispatch, and the prior Copilot workflows. A read-only query verified the live Gemini model and the completed proposal turn at 2,151 ms in PostgreSQL. |
| `npm.cmd run build` in `frontend` | **Passed**. |

Earlier live attempts encountered provider timeouts, and an intermediate gateway run returned an unavailable result. The adapter now reuses connections. Opted-in Gemini turns have a bounded 12-second planning deadline, with 12.8 seconds at the gateway. Local planning deadlines are unchanged. The first live Edge attempt displayed `PROVIDER_UNAVAILABLE` and the synthetic shipment remained planned. These are acceptance samples from one sandbox, with no production latency or availability guarantee.

After live verification, read-only queries confirmed V54 and zero acceptance tenants in `warehouse_os_test` and only V1–V2 in the development database. An exact-value credential scan found zero matches in the staged changes and six verification logs. Verification services stopped.

### Phase 14 live SQL generation

On 2026-11-28 IST, Gemini `gemini-3.1-flash-lite` produced structured proposals for the six synthetic scenarios below on isolated PostgreSQL at V58. Each proposal used an approved, warehouse-scoped projection. The gateway independently validated each query before authorized PostgreSQL execution. Proposal timings cover the HTTP call, model generation and validation, including a retry where indicated. Query timings cover the restricted PostgreSQL execution path.

| Synthetic question | Expected and actual count | Proposal | Execution |
| --- | ---: | ---: | ---: |
| Missing ASNs | 0 | 9,298 ms | 257 ms |
| Inventory positions | 0 | 1,264 ms | 182 ms |
| Waves | 0 | 1,218 ms | 200 ms |
| Shipments | 0 | 1,386 ms | 101 ms |
| Queued jobs | 1 | 14,919 ms with one retry | 204 ms |
| Failed integration messages | 0 | 1,108 ms | 121 ms |

The same run verified a separate live Gemini explanation for the authorized job query in 5,943 ms. The first exploratory run rejected an unapproved `public` relation before execution. After the prompt named the exact approved target, the inbound query passed and a later inventory call timed out. An intermediate run completed all six proposals in 1,594–4,014 ms without retries. The final test harness retried one `PROVIDER_TIMEOUT` for the queued job scenario. The application returns a controlled failure on rejected proposals or provider errors. These timings describe synthetic local acceptance, with no throughput or availability estimates.

### Phase 14 regression

Verification ran on Windows on 2026-11-28 IST with Java 21, live Keycloak and isolated PostgreSQL. The first full backend run reported one foreign-key failure in workbench validation for a warehouse with no operating configuration. V58 moves that linkage to the facility catalog. The final targeted test checks that workbench operations leave the operating configuration absent.

| Command | Actual outcome |
| --- | --- |
| `.\mvnw.cmd verify` with isolated PostgreSQL, signed Keycloak fixtures and local Python engine | **76 passed, 0 failed, 0 skipped**. Maven packaging succeeded. Includes the seeded V2–V58 upgrade and signed workbench security regression. |
| `.\mvnw.cmd '-Dtest=ConsoleAcceptanceTest#isolatesTheWorkbenchAndExecutesOnlyValidatedReads' verify` with `WAREHOUSE_TEST_WORKBENCH_GEMINI_MODEL` | **1 passed, 0 failed, 0 skipped**. Executed all 20 approved templates, asserted six fixture counts from live Gemini proposals, and verified the live explanation. |
| `& .\.venv\Scripts\python.exe -m pytest -q` and `pip check` in `ai-engine` | **81 passed**. Dependencies passed the consistency check. Starlette's AnyIO compatibility alias emits one deprecation warning. |
| `npm.cmd run build` in `frontend` | **Passed**. TypeScript verification and Vite production build succeeded. |
| `npm.cmd run test:e2e -- --timeout=180000` with `WAREHOUSE_E2E_WORKBENCH=true` and signed Edge fixtures | **8 passed, 0 failed, 0 skipped, 0 flaky**. The final V58 run completed in 2 minutes 53 seconds. It covered legacy workflows and explicit SQL validation, execution, saved queries, authorized CSV export and Database Explorer navigation. |

PostgreSQL read-only checks confirmed V58 and zero acceptance tenant fixtures in `warehouse_os_test`. The development database remains at V2. The verification PostgreSQL, Keycloak and Python processes stopped after testing. An exact-value check found neither the Gemini sandbox key nor the diagnostic database password in the staged changes or 29 verification logs and reports. Local SQL Workbench acceptance passed. The verified capability count stays at 19 of 24 (79.2%).

### Phase 15 acceptance

On 2026-11-29 IST, the focused `mvnw.cmd verify` run covering `LocalPostgresTest`, `MasterMigrationUpgradeTest`, `ConsoleAcceptanceTest` and five `InboundAcceptanceTest` workflows passed **17 tests with zero skips**. Java used signed Keycloak identities and isolated PostgreSQL. The seeded catalog survived V2–V62. `npm.cmd run build` passed. `pytest -q` passed **89 tests** and `pip check` passed. A controlled transport timeout test returned `PROVIDER_TIMEOUT`. Python and Java validated structured model contracts independently.

| Synthetic workflow | Verified evidence and outcome |
| --- | --- |
| Missing ASN | Restricted template returned the exact overdue ASN observation. |
| Inventory variance | Scoped reconciliation returned 12 WMS units and 6 external units. A separately authorized resolution was verified without changing physical stock. |
| Wave shortage and blocked pick | The exact wave shortage preceded replanning. A released pick explicitly linked to unfinished replenishment remained blocked until the authorized RF confirmation. Read-only verification passed for both cases. |
| Loading and shipping | Current verification established the closure block. Manual loading and closure cleared it. A separate incident linked a confirmed shipment to the actual outbox event and its synthetic failed delivery. |
| Scheduler and Integrator | Queued work linked to the assigned host. Worker recovery was verified after a separate operator action. A signed failed message yielded validation evidence. A conflicting latest attempt suppressed confirmation. |
| Missing evidence and publication safety | The report remained unknown. Versioned runbook publication, stale revision denial, feedback and retirement passed. Embedded description, article, knowledge and integration payload instructions stayed outside the model input. |
| Scope and state controls | Signed warehouse and tenant denial, restricted role denial, unknown corrective action rejection, cancellation and strict closure preconditions passed. |

The first full Java run with the external engine enabled exposed provider timeouts and rejected model output. It also ran a legacy assertion whose fixture requires a disabled provider. Partial runs retained collected evidence and a report. The regression and live-provider suites now use separate launches. The revised prompt passed a synthetic signal-only probe for wave, loading, Integrator, scheduler and insufficient evidence. Signed end-to-end Gemini results are tracked separately.

The full signed regression with the external provider disabled ran `mvnw.cmd verify` and passed **81 tests with zero failures or skips**. Maven packaged the backend. It covered all earlier Java workflows, isolated V2–V62 upgrade, provider-partial behavior, expired lease resumption, actual cross-tenant and cross-warehouse denial, and independent rejection of forged evidence references.

The second signed Gemini run passed inventory in 1,576 ms, scheduler in 1,002 ms, Integrator in 1,218 ms and insufficient evidence in 1,120 ms. A loopback SQL-engine failure left the wave plan partial despite a valid model response. Loading preserved its report after a timeout and then rejected a model response. The next revision samples one real evidence record per signal to give the model a smaller, distinct set of references. Independent validation still applies to every returned reference.

With prompt revision `warehouse-support-assessment-v3`, six operational signed scenarios passed against real synthetic records. The insufficient-evidence scenario in that run timed out and preserved its partial report. An isolated signed rerun passed that scenario and both independent Java analysis tests. The accepted sample latencies below cover the assessment call and are separate from evidence-collection duration.

| Operational scenario | Accepted Gemini assessment latency |
| --- | ---: |
| Inventory variance | 1,324 ms |
| Wave shortage | 2,102 ms |
| Loading verification | 1,044 ms |
| Confirmed shipment with failed delivery | 1,024 ms |
| Queued scheduler execution | 3,881 ms |
| Integration validation failure | 2,034 ms |
| Insufficient evidence | 1,715 ms |

The first Edge launch reached the new Support workflow and then failed the Console health job and outbox acknowledgement because the test worker was disabled. After enabling the existing worker and the controlled loopback receiver, `npm.cmd run test:e2e -- --timeout=180000` passed all **8 tests with zero failures, skips or flakes** in 2 minutes 49 seconds. The run included the Support, Copilot, Workbench, Console and Integrator workflows.

After fixture cleanup, read-only checks confirmed V62 and zero acceptance tenants or support incident fixtures in `warehouse_os_test`. The development database remained at V2. The verification services stopped. Exact-value scans found no Gemini or project PostgreSQL credential matches in the staged changes or 41 verification logs and reports.

## Security and Technical Debt

- Catalog paths require an authenticated access token plus a persisted scope grant. Signed-token and browser tests exercised restricted writes, stale updates, and cross-tenant and cross-warehouse access. The API rechecks disabled profiles and revoked grants on subsequent requests.
- Business mutations and before/after snapshots share a transaction. The runtime account has append/read access to audit storage and lacks modification and migration-history access. Rejected anonymous attempts record a server-generated correlation ID. Passwords and bearer headers are excluded from audit inputs.
- The browser uses memory-only Keycloak tokens, PKCE, and protected routes. Test guards require the dedicated database before Spring migrations and check the authenticated session's database before Playwright fixture writes. Browser trace, screenshot, and video capture are disabled for credential-bearing tests.
- Logout ends the browser session and revokes its refresh token. An issued access token remains valid until expiry, subject to database authorization on every request. Action visibility refreshes on sign-in or page reload.
- Single-user tooling still uses a fixed localhost PostgreSQL role name. Shared production deployment needs managed secrets, HTTPS, migration orchestration and retention policies. Phase 12 verified narrow application binding and real Keycloak client-credentials tokens.
- Master data uses separate item, warehouse, partner and reason-code grants. The runtime can insert and version records and has no physical-delete permission on the master tables. Scoped writes and audit snapshots share a transaction. Address and contact history requires audit access.
- The quality check evaluates records on request. The initial implementation uses substring search with server-side pagination and uses origin and destination addresses for route definitions. Operational scheduling, multi-stop routing, and production-scale search optimization are future work.
- Inbound permissions separately cover planning, receiving, quality, inventory, putaway, and policy changes. Receipt scans and external imports have transactional replay protection. Inventory transactions, confirmations, task histories, and the event outbox are append-only for the runtime role.
- Putaway moves full intake details. Writes serialize per warehouse for local consistency. Production volume benchmarking, integrated scanner hardware validation and production outbox delivery remain pending.
- The Inventory workflow supports whole-LPN moves and audited partial splits after receiving. Cross-warehouse transfer posting and in-transit accounting are deferred. Unregistered stock discovered during a physical count requires supervised investigation and receiving. Expired reservations stop consuming availability immediately. Their terminal history is written through an explicit expiry action.
- Outbound eligibility is a point-in-time preview. Bulk previews evaluate each order independently. Wave planning shares one supply budget across its lines and release revalidates the snapshot. Accepted order headers support conditional amendment. Demand changes follow the cancellation or split workflow.
- Wave viewing, creation, planning, release, hold, cancellation, template management and diagnostics use separate permissions. Wave history remains append-only. The runtime can initialize outbound fulfillment with zero execution quantities and can apply controlled allocation counters only through the scoped release function. Pick, pack and ship counters remain protected.
- Wave drafts can overlap. An active release owns the entire order until supported reversal or future completion. Warehouse-level serialization favors correctness. Representative concurrency benchmarking and finer-grained locking remain open.
- Execution adds permission-separated claims, assignments, RF work, discrepancy recovery, reopening and reprints. Scoped database functions require movement evidence for allocation, pick and pack counter changes. The existing warehouse lock prioritizes correctness over parallel warehouse writes.
- Replenishment relocates existing allocations. Uncommitted strict shortages still require a new allocatable plan. Cartonization and trailer capacity use conservative dimensional fits. Printer hardware, carrier interfaces and route optimization remain pending.
- Shipping separates planning, RF loading, unloading, verification, closure, reopening, confirmation, dispatch, documents and diagnosis permissions. An authorized confirmation is the sole shipping command that deducts stock and reconciles protected outbound counters to inventory proof. Confirmation, deduction, audit and outbox share a transaction.
- Shipping uses the existing warehouse write lock and one shared dock occupancy model. The local acceptance used keyboard scanner input and internal text documents. Physical scanner and printer validation, carrier certification, live transport tracking, cross-warehouse transfer accounting and post-shipment reversal workflows remain pending. Schedule changes to shipping and outbound policies between active loads, since a changed revision invalidates pending confirmation and a partially confirmed trailer cannot reopen.
- Console uses one local execution worker. PostgreSQL preserves work and claim history across restarts. Distributed failover and scale remain unverified. Integration HTTP delivery is restricted to approved loopback receivers. SFTP, SOAP and EDI remain reserved protocol contracts. Local verification used simulated external systems. Physical index integrity checks and live client connectivity remain outside verified coverage.
- Copilot's loopback engine has its own bearer. Spring checks scopes, ownership, tool permissions and typed arguments. Local rule coverage is bounded to registered intents. Contextual analysis is explicit. Knowledge uses English full-text search. Data erasure after expiry uses an authorized maintenance call. Optional fixed-label Gemini classification passed live sandbox acceptance. Transient provider errors and timeouts remain possible.
- The SQL Workbench uses a separate PostgreSQL login and scoped security-barrier views. SQLGlot and the Spring compiler admit a bounded projection query with bound parameters. Authorizations expire and permission changes invalidate them. Direct PostgreSQL clients retain the platform's default public catalog metadata access. Ad-hoc joins, CTEs and subqueries remain outside the approved grammar. Cost estimates and the local process concurrency cap need validation against production-scale data. The model sees only approved metadata and a result-presence flag when explaining an execution.
- Support leases one bounded read step per request. Expired leases consume execution budget and stale results cannot attach to a cancelled plan. The evidence view rechecks current source grants and hides expired facts. The history retains metadata and links. User and document text stay local.
- Recovery holds the warehouse and target while validating and committing a step. Short IAM share locks serialize edit and revocation with the final participant recheck. Throughput under large numbers of active warehouses remains unbenchmarked. Console recovery is limited to registered health-check jobs. Integrator uses at-least-once delivery and the original event key. Irreversible or unknown effects rely on authorized specialist review.
- Predictive accuracy and workload optimization on representative production history remain unverified. Labor calculations use explicit capacity estimates and recorded zones. Validated topology distances, calibrated staffing, multi-day forecast intervals and long-term drift baselines require additional operating data.
- Automation uses loopback HTTP and warehouse-level serialization. It distinguishes delivered commands, simulator acknowledgements and confirmed warehouse transactions. Ambiguous handoffs stay visible for review. Equipment-specific transports, site validation, physical print checks and throughput measurement remain open.
- The Phase 15 Vite entry chunk measured 508.77 kB minified and 146.54 kB gzip. Support, SQL Workbench, Recovery and Administration load by route. The V77 test-realm build measured 478.63 kB minified and 139.55 kB gzip for the entry and 12.47 kB minified for Administration. The production build emitted no chunk-size warning.
- Windows JAR locking remains a developer environment constraint if the running backend holds the executable. Hosted CI and strict container scans pass. A test coverage gate and production deployment remain pending. Maven still prints a Mockito dynamic-agent warning on Java 21.

## Architecture and Next Milestone

Phase 4 keeps the Spring Boot modular monolith, schema ownership, and React TypeScript architecture. IAM grants live in PostgreSQL. Keycloak owns authentication and signing keys. The local setup uses the ZIP distribution and a workspace PostgreSQL cluster. It introduces no Docker dependency or application credential store. Catalog navigation now has URL-backed scope state. Early flat endpoint paths remain superseded by the verified parent-relative catalog design.

**Phase 17 acceptance:** Complete for local development and the authorized Gemini sandbox. The existing 24-capability ledger has no separate predictive intelligence group. Representative production history, calibrated staffing and physical travel distances remain unavailable for production model evaluation. [Intelligence API and limitations](docs/intelligence.md)

**Current milestone** is Phase 20 release acceptance. The original six image findings and two newly reported Go findings were remediated. Hosted CI on `main` and the gated `v0.1.1` release passed. The remaining acceptance check is automatic startup following a fresh Windows sign-in. The original development database and isolated deployment schema use V79. [Deployment guide](docs/deployment.md) · [Final release report](FINAL_RELEASE_REPORT.md)

## Milestone Maintenance

Update this file before closing each milestone. Rerun relevant build and test commands and record the date, environment, results, and verification limits. Keep capability IDs stable and recalculate completion from verified groups. Record and explain changes to the denominator.
