# WarehouseOS

WarehouseOS is an enterprise warehouse management system. The PostgreSQL-backed foundation covers tenants, companies, warehouses, zones and locations. Keycloak sign-in and scoped permissions protect operations from receiving through dispatch, plus the Console and Integrator workspaces. Receiving and outbound execution share the inventory ledger. Persistent jobs and integration deliveries link back to the domain records and audit trail. See the [verification ledger](DEVELOPMENT_STATUS.md) for acceptance results.

## Hackathon submission

WarehouseOS uses React and TypeScript for the operator console, a Java 21 and Spring Boot modular monolith for warehouse operations, PostgreSQL and Flyway for enterprise data, Keycloak for OpenID Connect, and a private FastAPI engine for bounded AI tools and analytical calculations.

When an order stalls, an operator needs to connect demand, on-hand stock, allocation, physical work and system failures. WarehouseOS links those records across the warehouse workflow and gives authorized users scoped diagnostics, evidence-based investigations and controlled recovery.

- The public demo uses the assigned ngrok Free HTTPS address. The address stays the same across restarts, and the demo is available while the laptop and services are online. [Open WarehouseOS](https://cilantro-apple-cardinal.ngrok-free.dev)
- Configure the free static ngrok domain, start or stop the demo, and enable Windows sign-in startup. [Public demo commands](docs/deployment.md#set-up-the-ngrok-free-domain)
- Follow the reviewer sign-in, synthetic sample workflows and known limitations. [Demo guide](docs/demo-guide.md)
- Find source, release verification and CI on the [public WarehouseOS repository](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System).
- Open the [Operational Documentation Index](output/pdf/Documentation_Index.pdf) with the companion manuals in the same folder. [Manual authoring instructions](docs/operational-manuals/README.md)
- Download the [hackathon submission ZIP](output/WarehouseOS_Hackathon_Submission.zip) or open the [submission index](output/SUBMISSION_INDEX.md), [final project report](output/technical/Final_Project_Report.pdf) and [editable presentation](output/presentation/WarehouseOS_Hackathon_Presentation.pptx).
- See the application boundaries, warehouse domains and database design. [System architecture](docs/architecture.md) · [Relational foundation](docs/enterprise-foundation.md)
- See release setup, zero-cost hosting options and the public acceptance checklist. [Deployment guide](docs/deployment.md) · [Verification ledger](DEVELOPMENT_STATUS.md)
- See the consolidated manual UAT findings and release decisions. [UAT backlog](docs/uat-backlog.md)

The light workspace uses a permission-aware collapsible sidebar, compact tables and forms, and a warehouse overview with counts read from the selected warehouse. The same Inter typography and blue accent carry through the Keycloak login page, operator workspaces, and public landing page.

Prepared by Harsh Kumar. Hosted regression on `main` passed 101 Java, 133 Python and nine authenticated Edge tests, including an isolated seeded V2–V79 upgrade. All five images in `v0.1.1` passed strict Trivy verification and are publicly available by immutable digest. [Container release](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/releases/tag/v0.1.1) · [Hosted CI](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/50309294147) · [Image security review](docs/container-security.md)

**Phase 20 acceptance, 19 December 2026 IST.** The public ngrok demo passed Keycloak sign-in, warehouse reads, access denials and logout with `GFG_user`. All 19 protected V79 table fingerprints matched. Capability 24 remains partial until a real Windows sign-out and sign-in demonstrates unattended startup. Verified coverage is **23/24 (95.83%)**. [Release report](FINAL_RELEASE_REPORT.md) · [Windows acceptance procedure](docs/deployment.md#verify-a-real-windows-sign-in)

## 1. Check your tools

Open this folder in VS Code and use PowerShell in the integrated terminal.

```powershell
java -version
javac -version
git --version
git status --short --branch
node --version
npm.cmd --version
python --version
code.cmd --version
```

Use JDK 21 and Node.js 20.19+ or 22.12+ (on the 22.x line). The Maven Wrapper downloads the pinned Maven distribution and build dependencies on its first run. The Windows development and laptop demo paths run natively. CI and the Linux deployment path use Compose.

## 2. Test and run the backend

From the repository root:

```powershell
Set-Location backend
.\mvnw.cmd verify
java -jar .\target\warehouseos-0.1.0-SNAPSHOT.jar
```

`verify` compiles, runs the HTTP tests on a random port, and packages the app. `java -jar` runs it on loopback port 8080. The default `standalone` profile starts with database connections and migrations disabled.

In a second terminal:

```powershell
curl.exe --fail --silent --show-error --write-out '\nHTTP %{http_code}\n' 'http://127.0.0.1:8080/actuator/health'
```

Expect HTTP `200` and status `UP`. Press Ctrl+C in the server terminal to stop it. If the wrapper cannot locate Java, set `JAVA_HOME` to your JDK 21 installation directory in that terminal.

## 3. Run the administration frontend

Use the `local` backend and configure Keycloak 26.8.2 on port 8180 with the [identity setup guide](docs/identity-and-audit.md). Its native Windows ZIP uses the installed Java 21 and a 512 MB heap cap. From a second terminal at the repository root:

```powershell
Set-Location frontend
npm.cmd ci
npm.cmd run build
npm.cmd run dev
```

`ci` installs the locked project dependencies. `build` type-checks and bundles the app. `dev` starts the local frontend at [127.0.0.1:5173](http://127.0.0.1:5173). Use the backend's `local` profile from step 4 to enable administration APIs. Vite proxies the API and health requests.

Starting with an empty database, add a tenant and open its companies. Add a company, open its warehouses, and continue into zones and locations. Use the breadcrumb to return to a parent. Each list supports creation, editing, deletion, and server-side pagination. Delete child records before deleting a parent.

Open **Master data**, pick a tenant, and create a category or item. Item detail contains alternate units, packaging, dimensions, barcodes, warehouse settings, quality checks, and history. Pick a warehouse within Warehouse configuration or Storage rules. Warehouse-only accounts can see items with an active assignment to their authorized warehouse. Deactivation keeps master records available for history and future transaction references.

Open **Inbound** and select a warehouse. Configure its operating locations and receiving policy, then use Purchase Orders, ASN Management, and the Receiving Workbench. The RF receiving and putaway forms accept scanner or keyboard input. Follow the [Inbound setup and API guide](docs/inbound.md).

Open **Inventory** to view stock and transaction evidence, place holds or reservations, request adjustments or movements, and execute counts. Use WarehouseOS snapshots and external CSV import to investigate differences. The [Inventory guide](docs/inventory.md) documents setup, permissions, APIs, events, and the diagnostic SQL templates.

Open **Outbound** to create or import orders, review failed records, and manage validated demand, holds, cancellations, splits, and backorders. The Outbound Planner applies warehouse-local policy to a preview of eligible stock. Follow the [Outbound guide and contracts](docs/outbound.md).

Open **Waves** to configure an allocation strategy and release policy, optionally create a wave template, and select validated outbound demand. Plan the wave to review candidates, shortages and replenishment requirements. Authorize release from **Wave Release** to create firm reservations and initial pick tasks. **Wave Monitor** links to the allocation and task evidence. See the [Wave planning guide and contracts](docs/waves.md).

Open **Execution** to manage the task queue, confirm RF replenishment and picks, pack order-specific cartons, print internal labels, and scan sealed cartons into staging. The Wave Execution Monitor displays confirmed allocated, picked, packed and staged units. See the [execution guide and contracts](docs/execution.md).

If port 8080 is occupied, append `--server.port=8082` to the backend command and use port 8082 in the health check. Set `$env:WAREHOUSE_BACKEND_ORIGIN = 'http://127.0.0.1:8082'` in the frontend terminal before starting Vite.

The Windows launcher starts the stack from an approved JAR and keeps Flyway disabled. Use `start-warehouseos.ps1 -BackendJar <path> -BackendPort 8082`, `status-warehouseos.ps1`, and `stop-warehouseos.ps1` from the repository root. The [enterprise administration guide](docs/enterprise-administration.md) covers ports, process ownership, creating an authorized demo user, and accessing the dashboard.

Add `-Ai` to start FastAPI and share a fresh loopback credential with Spring. Use `-PythonPath` if the locked Python environment lives outside the default project venv. To enable Gemini for an authorized sandbox, also pass `-GeminiCredentialFile` pointing to its Windows DPAPI file. The default model is `gemini-3.1-flash-lite`. Use synthetic prompts for the free-tier sandbox. `-OperationsWorker` enables the local scheduler with the configured host code. [Copilot configuration](docs/copilot.md)

The Administration workspace shows effective settings, policy revisions and maintenance status. The policy editor can stage, validate and activate receiving, putaway, inventory, outbound, shipping, allocation, wave release, picking and automation revisions. Replenishment uses the wave release policy. Draft actions require both management grants and the corresponding schema. [Policy workflow](docs/enterprise-administration.md#warehouse-policy-drafts)

Open **Administration** to inspect effective settings and policy revisions. Authorized operators can use the **System and database health** view for aggregate health and contention evidence. The [production operations runbook](docs/production-operations.md) explains how to drain scheduler work for maintenance, verify backups and run isolated workload checks.

## 4. Connect local PostgreSQL and run Flyway

The consolidated development installation uses V79. Its V70 database was backed up and upgraded in place after a successful isolated restore and migration. The Windows launcher uses the verified schema with Flyway disabled. Test future upgrades on an isolated restore before applying them to development.

### Start the project database

From the repository root in PowerShell:

```powershell
.\database\local-postgres.ps1 -Action Start
Set-Location backend
.\mvnw.cmd verify
java -jar .\target\warehouseos-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
```

`Start` uses the installed PostgreSQL 18 binaries to create a cluster under `.local\postgres-dev`. It listens on `127.0.0.1:55432` and exports the connection settings into this terminal. The script encrypts the generated credentials for this Windows user and machine and keeps them under the ignored `.local` directory. Use `-PostgresBin` if PostgreSQL is installed elsewhere.

The `local` profile applies Flyway migrations using separate migration credentials, validates the database mapping with the runtime role, and serves the authenticated administration API. Run the health check in step 2 after starting the app. Flyway records migrations in `warehouseos_meta.flyway_schema_history`.

After stopping the backend, run these commands from the repository root:

```powershell
.\database\local-postgres.ps1 -Action Status
.\database\local-postgres.ps1 -Action Stop
Remove-Item Env:WAREHOUSE_TEST_POSTGRES, Env:WAREHOUSE_DB_URL, Env:WAREHOUSE_DB_USER, Env:WAREHOUSE_DB_PASSWORD -ErrorAction SilentlyContinue
Remove-Item Env:WAREHOUSE_MIGRATION_USER, Env:WAREHOUSE_MIGRATION_PASSWORD -ErrorAction SilentlyContinue
```

`Stop` stops the project cluster and preserves its data for the next `Start`.

### Connect an existing PostgreSQL instance

From an administrator connection to the existing local server's `postgres` database, run these commands once in `psql`:

```sql
CREATE ROLE warehouse_app LOGIN;
\password warehouse_app
CREATE ROLE warehouse_runtime LOGIN;
\password warehouse_runtime
CREATE DATABASE warehouse_os OWNER warehouse_app;
REVOKE CONNECT ON DATABASE warehouse_os FROM PUBLIC;
GRANT CONNECT ON DATABASE warehouse_os TO warehouse_runtime;
```

The migration role owns the project database. The runtime role receives its table grants from Flyway. Both roles run without cluster administrator privileges. PostgreSQL's Windows installer places `psql.exe` in its versioned `bin` folder.

Stop the standalone backend with Ctrl+C. In the same backend terminal, load the application role password and start with the `local` profile:

```powershell
$env:WAREHOUSE_DB_PASSWORD = (Get-Credential -UserName 'warehouse_runtime' -Message 'WarehouseOS runtime database').GetNetworkCredential().Password
$env:WAREHOUSE_MIGRATION_PASSWORD = (Get-Credential -UserName 'warehouse_app' -Message 'WarehouseOS Flyway owner').GetNetworkCredential().Password
java -jar .\target\warehouseos-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
```

The default URL is `jdbc:postgresql://127.0.0.1:5432/warehouse_os`. The local profile includes database connectivity in Actuator health. Flyway applies the migrations under `warehouse_app` and the application uses `warehouse_runtime`.

Run the health check again and connect to `warehouse_os` as `warehouse_app` to verify the schemas and migration:

```sql
SELECT schema_name FROM information_schema.schemata
WHERE schema_name IN ('tenant', 'facility', 'master', 'config', 'audit', 'iam', 'warehouseos_meta',
                      'inbound', 'inventory', 'quality', 'putaway', 'task', 'event', 'outbound', 'wave',
                      'replenishment', 'picking', 'packing', 'shipping', 'loading', 'yard', 'transport',
                      'scheduler', 'integration', 'monitoring')
ORDER BY schema_name;

SELECT version, description, success
FROM warehouseos_meta.flyway_schema_history
WHERE version IS NOT NULL
ORDER BY installed_rank;
```

After migration in an authorized database, expect successful SQL versions `1` through `79` and the schemas listed above. Clear both database passwords from the terminal environment after stopping the backend.

## 5. Run the PostgreSQL and browser tests

From the root, start the isolated test database and run the integration tests:

```powershell
.\database\local-postgres.ps1 -Action Start -TestDatabase
$env:WAREHOUSE_TEST_POSTGRES = 'true'
Set-Location backend
.\mvnw.cmd verify
```

Use the [test realm and fixtures](docs/identity-and-audit.md#audit-and-verification) for authenticated HTTP and browser tests. Keep PostgreSQL running and launch the packaged backend with the `local` profile and test issuer in the same terminal. Start Vite with the test realm in a separate frontend terminal. In a third terminal, supply the test account credentials as environment variables and run:

```powershell
Set-Location frontend
$env:WAREHOUSE_E2E_URL = 'http://127.0.0.1:5173'
npm.cmd run test:e2e
```

Playwright uses the installed Microsoft Edge by default. Set `WAREHOUSE_E2E_BROWSER` to `chrome` to use an installed Google Chrome. Browser tests use the real API and check the session's database before creating fixtures. After browser testing, run `.\database\clean-master-browser-fixtures.ps1` from a repository terminal with the test database connection and migration credentials. It targets only the Phase 5 fixture prefix in `warehouse_os_test`. Stop the app and Vite before stopping PostgreSQL or rebuilding the running JAR on Windows.

To include the V2 upgrade check in Maven, load the local cluster administrator password into `WAREHOUSE_UPGRADE_ADMIN_PASSWORD` in the test terminal using `Get-Credential` or the ignored Windows-encrypted credential generated by the local PostgreSQL script. The test creates a uniquely named disposable database, applies V1–V2, seeds a small catalog, and upgrades it through the latest migration. Clear that variable before launching the backend or browser. Stop the browser test backend and worker before running `.\database\clean-inbound-browser-fixtures.ps1`, `.\database\clean-outbound-browser-fixtures.ps1` and the master-data cleanup. Inbound cleanup includes the Console, Integrator, Copilot, SQL Workbench, Support, Recovery, Intelligence and Automation fixtures.

For local Console use, enable `WAREHOUSE_OPERATIONS_WORKER_ENABLED` on the backend and register the configured host. Use the documented Keycloak service identities and approved receiver references for transport checks. The full Phase 12 browser suite uses `WAREHOUSE_E2E_OPERATIONS=true` and the controlled loopback receiver under `frontend/e2e/fixtures`. See the [Console and Integrator operating guide](docs/operations.md).

For local Copilot use, start the [Python intent service](ai-engine/README.md) and pass the same internal bearer and port to Spring. The extended Edge workflow uses `WAREHOUSE_E2E_COPILOT=true` with the isolated test database, live Keycloak and a running Python engine. The signed backend fixture runs when the engine port and existing signed-test settings are present. Use the [Copilot API and operating guide](docs/copilot.md) for permissions, retention, Knowledge Center and provider verification.

The [SQL Workbench and Database Explorer](docs/workbench.md) use the same local engine and a separate PostgreSQL diagnostic login provisioned by the project helper. Use `WAREHOUSE_E2E_WORKBENCH=true` to include the authenticated workbench browser workflow.

The [AI Support Engineer](docs/support.md) uses the existing Keycloak session, restricted Workbench and Python engine for incident investigation, review-only resolution plans and read-only verification. Use `WAREHOUSE_E2E_SUPPORT=true` for the authenticated support workflow against the isolated test database.

The [Recovery Control Center](docs/recovery.md) turns eligible investigation evidence into separately approved Console, Integrator and Wave Planning commands. Use `WAREHOUSE_E2E_RECOVERY=true` to run the authenticated recovery workflow against the isolated test database.

The [AI Intelligence workspace](docs/intelligence.md) provides scoped forecasting, risk assessment, labor scenarios and model review. It runs on the installed local Python environment. Use `WAREHOUSE_E2E_PREDICTION=true` to exercise synthetic dataset capture, forecast evaluation and incident linkage in authenticated Edge tests.

The [Automation Console](docs/automation.md) provides scoped WarehouseOS HTTP simulators for pick-to-light, conveyor and barcode scans, sorter routing, printing and heartbeats. Use `WAREHOUSE_E2E_AUTOMATION=true` to exercise the authenticated PTL browser workflow. The simulator runs on loopback and requires no equipment.

The [production operations guide](docs/production-operations.md) covers protected instance diagnostics, maintenance and retention, isolated backup and restore, and the scheduler and Workbench query baselines. If a local JVM is running from `backend/target`, use a separate build output or source copy for verification. The active development database can remain on its approved Flyway version while the isolated test database verifies a newer migration.

After local work, stop Spring Boot, Vite, Keycloak and the Python intent service with Ctrl+C in their terminals. Stop the project PostgreSQL cluster with `.\database\local-postgres.ps1 -Action Stop`. See the [verification ledger](DEVELOPMENT_STATUS.md) for actual backend, frontend and browser test results.

See [Enterprise Foundation API](docs/enterprise-foundation.md), [Master Data API and data dictionary](docs/master-data.md), [Master Data OpenAPI](docs/master-data.openapi.yaml), [Shipping API and operating contract](docs/shipping.md), and [development progress](docs/development-progress.md).

[DEVELOPMENT_STATUS.md](DEVELOPMENT_STATUS.md) is the verified project audit. Refresh it after each development milestone using the verification and maintenance rules in that file.

## Repository layout

| Folder | Responsibility |
| --- | --- |
| `backend/` | Spring Boot application, tests and Flyway migrations |
| `frontend/` | React and TypeScript app |
| `database/` | Database documentation and future seed data and diagnostic views |
| `ai-engine/` | Copilot intent service, pinned Python dependencies and evaluation fixtures |
| `infrastructure/` | Future deployment and integration infrastructure |
| `docs/` | [Architecture and milestone plan](docs/architecture.md) |
