# WarehouseOS

WarehouseOS is an enterprise warehouse management system. The Enterprise Foundation milestone provides a PostgreSQL-backed catalog for tenants, companies, warehouses, zones, and locations.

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

Use JDK 21 and Node.js 20.19+ or 22.12+ (on the 22.x line). The Maven Wrapper downloads the pinned Maven distribution and build dependencies on its first run. Docker and a global Maven installation are optional for future work. This milestone runs directly on Windows.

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

Keep the backend running. From a second terminal at the repository root:

```powershell
Set-Location frontend
npm.cmd ci
npm.cmd run build
npm.cmd run dev
```

`ci` installs the locked project dependencies. `build` type-checks and bundles the app. `dev` starts the local frontend at [127.0.0.1:5173](http://127.0.0.1:5173). Use the backend's `local` profile from step 4 to enable administration APIs. Vite proxies the API and health requests.

Starting with an empty database, add a tenant and open its companies. Add a company, open its warehouses, and continue into zones and locations. Use the breadcrumb to return to a parent. Each list supports creation, editing, deletion, and server-side pagination. Delete child records before deleting a parent.

If port 8080 is occupied, append `--server.port=8082` to the backend command and use port 8082 in the health check. Set `$env:WAREHOUSE_BACKEND_ORIGIN = 'http://127.0.0.1:8082'` in the frontend terminal before starting Vite.

## 4. Connect local PostgreSQL and run Flyway

### Start the project database

From the repository root in PowerShell:

```powershell
.\database\local-postgres.ps1 -Action Start
Set-Location backend
.\mvnw.cmd verify
java -jar .\target\warehouseos-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
```

`Start` uses the installed PostgreSQL 18 binaries to create a cluster under `.local\postgres-dev`. It listens on `127.0.0.1:55432` and exports the connection settings into this terminal. The script encrypts the generated credentials for this Windows user and machine and keeps them under the ignored `.local` directory. Use `-PostgresBin` if PostgreSQL is installed elsewhere.

The `local` profile applies Flyway migrations, validates the database mapping, and serves the administration API. Run the health check in step 2 again after starting the app. Flyway records migrations in `warehouseos_meta.flyway_schema_history`.

After stopping the backend, run these commands from the repository root:

```powershell
.\database\local-postgres.ps1 -Action Status
.\database\local-postgres.ps1 -Action Stop
Remove-Item Env:WAREHOUSE_TEST_POSTGRES, Env:WAREHOUSE_DB_URL, Env:WAREHOUSE_DB_USER, Env:WAREHOUSE_DB_PASSWORD -ErrorAction SilentlyContinue
```

`Stop` stops the project cluster and preserves its data for the next `Start`.

### Connect an existing PostgreSQL instance

From an administrator connection to the existing local server's `postgres` database, run these commands once in `psql`:

```sql
CREATE ROLE warehouse_app LOGIN;
\password warehouse_app
CREATE DATABASE warehouse_os OWNER warehouse_app;
```

The role owns only the project database and needs no cluster administrator privileges. PostgreSQL's Windows installer places `psql.exe` in its versioned `bin` folder. For example, with PostgreSQL 18, use `& "$env:ProgramFiles\PostgreSQL\18\bin\psql.exe" -U postgres -h 127.0.0.1 -d postgres -W`.

Stop the standalone backend with Ctrl+C. In the same backend terminal, load the application role password and start with the `local` profile:

```powershell
$env:WAREHOUSE_DB_PASSWORD = (Get-Credential -UserName 'warehouse_app' -Message 'WarehouseOS local database').GetNetworkCredential().Password
java -jar .\target\warehouseos-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
```

The defaults are `jdbc:postgresql://127.0.0.1:5432/warehouse_os` and user `warehouse_app`. Set `WAREHOUSE_DB_URL` or `WAREHOUSE_DB_USER` in the same terminal if your setup differs. The local profile includes database connectivity in Actuator health. Flyway applies the foundation migration and records it in `warehouseos_meta.flyway_schema_history`.

Run the health check again and connect to `warehouse_os` as `warehouse_app` to verify the schemas and migration:

```sql
SELECT schema_name FROM information_schema.schemata
WHERE schema_name IN ('tenant', 'facility', 'master', 'config', 'audit', 'warehouseos_meta')
ORDER BY schema_name;

SELECT version, description, success
FROM warehouseos_meta.flyway_schema_history
WHERE version IS NOT NULL
ORDER BY installed_rank;
```

Expect all six schemas and successful versions `1` and `2`. Once the app stops, remove the password from the terminal environment with `Remove-Item Env:WAREHOUSE_DB_PASSWORD`.

## 5. Run the PostgreSQL and browser tests

From the root, start the isolated test database and run the integration tests:

```powershell
.\database\local-postgres.ps1 -Action Start -TestDatabase
$env:WAREHOUSE_TEST_POSTGRES = 'true'
Set-Location backend
.\mvnw.cmd verify
```

For browser tests, keep PostgreSQL running and launch the packaged backend with the `local` profile in the same terminal. Start Vite in a separate frontend terminal as described in step 3. In a third terminal:

```powershell
Set-Location frontend
$env:WAREHOUSE_E2E_URL = 'http://127.0.0.1:5173'
npm.cmd run test:e2e
```

Playwright uses the installed Microsoft Edge by default. Set `WAREHOUSE_E2E_BROWSER` to `chrome` to use an installed Google Chrome. Browser tests use the real API and create and remove records in the test database. Stop the app and Vite before stopping the PostgreSQL cluster or rebuilding the running JAR on Windows.

See [Enterprise Foundation API](docs/enterprise-foundation.md) and [development progress](docs/development-progress.md) for scope, constraints, and remaining work.

[DEVELOPMENT_STATUS.md](DEVELOPMENT_STATUS.md) is the verified project audit. Refresh it after each development milestone using the verification and maintenance rules in that file.

## Repository layout

| Folder | Responsibility |
| --- | --- |
| `backend/` | Spring Boot application, tests and Flyway migrations |
| `frontend/` | React and TypeScript app |
| `database/` | Database documentation and future seed data and diagnostic views |
| `ai-engine/` | Future Copilot and incident investigation service |
| `infrastructure/` | Future deployment and integration infrastructure |
| `docs/` | [Architecture and milestone plan](docs/architecture.md) |
