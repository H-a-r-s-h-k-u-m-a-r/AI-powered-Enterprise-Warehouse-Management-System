# Identity, Warehouse Access, and Audit

## Local Keycloak

Use the [official Keycloak 26.8.2 release ZIP](https://github.com/keycloak/keycloak/releases/tag/26.8.2), which supports [Java 21 and Windows](https://www.keycloak.org/server/supported-configurations). The verified ZIP used SHA-256 `321ffee62ec28fab18fe885d8cd62cc814edce72a35cd062dc81b504c1a406b3`. Check the hash with `Get-FileHash -Algorithm SHA256` before extracting under the ignored `.local\keycloak` directory. The local setup uses one loopback process and its development database, with a 128 MB initial and 512 MB maximum JVM heap.

In a PowerShell terminal at the repository root, set `$env:KEYCLOAK_HOME` to the extracted directory and `$env:JAVA_HOME` to JDK 21, then run the following commands.

```Powershell
$importDir = Join-Path $env:KEYCLOAK_HOME 'data\import'
New-Item -ItemType Directory -Path $importDir -Force | Out-Null
Copy-Item .\infrastructure\keycloak\warehouseos-realm.json $importDir
$env:KC_BOOTSTRAP_ADMIN_USERNAME = 'local-admin'
$env:KC_BOOTSTRAP_ADMIN_PASSWORD = [Net.NetworkCredential]::new('', (Read-Host 'Keycloak admin password' -AsSecureString)).Password
$env:JAVA_OPTS_KC_HEAP = '-Xms128m -Xmx512m'
$env:JAVA = Join-Path $env:JAVA_HOME 'bin\java.exe'
& (Join-Path $env:KEYCLOAK_HOME 'bin\kc.bat') start-dev --http-host=127.0.0.1 --http-port=8180 --hostname=http://127.0.0.1:8180 --import-realm
```

Open the admin console at [127.0.0.1:8180](http://127.0.0.1:8180). In the `warehouseos` realm create a user and set its credentials in Keycloak. Copy its user ID from the console. Treat that ID as the immutable OIDC subject. Import is for a new realm. Configure redirect and logout URLs through the console if an existing realm or another Vite origin is used.

Startup bootstrap settings apply when the master realm is first created. For an initialized directory, stop Keycloak before using its [offline administrator recovery command](https://www.keycloak.org/server/bootstrap-admin-recovery) to set up a temporary operator with your own password. Use that operator to create your own persistent administrator.

Start PostgreSQL and the backend under the `local` profile so that Flyway applies V3–V5. Stop the backend with Ctrl+C in its terminal while keeping PostgreSQL running. From the repository root of that database-configured terminal, bind the first platform administrator:

```Powershell
.\database\bootstrap-identity.ps1 -Subject '<Keycloak user ID>' -DisplayName 'WarehouseOS administrator'
```

The command runs with the migration account on the local cluster. It binds a subject to the built-in platform role. Subsequent profile and grant management uses the authenticated IAM screens. Restart the backend, start Vite, then choose Sign in with Keycloak. Remove the bootstrap password from the environment after stopping Keycloak.

After applying the migrations and provisioning the first identity, the backend can run without the migration credentials. Clear `WAREHOUSE_MIGRATION_USER` and `WAREHOUSE_MIGRATION_PASSWORD` from the backend process environment and start it with `--spring.flyway.enabled=false`. Run future migrations separately with the owner credentials before restarting the runtime process.

The SPA uses authorization code with PKCE S256, stores tokens in adapter memory, refreshes them before API calls, and uses Keycloak logout. The realm config restricts redirect origins to `http://127.0.0.1:5173`. The API accepts RS256 access tokens for the configured issuer and `warehouseos-api` audience with an expiry and subject. Keycloak owns password and signing-key management. Grant decisions use the active application profile matched by issuer and subject.

| Setting | Local default or purpose |
| --- | --- |
| `WAREHOUSE_OIDC_ISSUER` | `http://127.0.0.1:8180/realms/warehouseos`. Use the exact issuer without a trailing slash. |
| `WAREHOUSE_OIDC_AUDIENCE` | `warehouseos-api`, supplied by the Keycloak access-token audience mapper. |
| `VITE_WAREHOUSE_OIDC_URL` / `VITE_WAREHOUSE_OIDC_REALM` | `http://127.0.0.1:8180` / `warehouseos`. |
| `VITE_WAREHOUSE_OIDC_CLIENT` | `warehouseos-web`, a public client. |
| `WAREHOUSE_MIGRATION_USER` / `WAREHOUSE_MIGRATION_PASSWORD` | Flyway DDL owner. The local bootstrap uses `warehouse_app`. |
| `WAREHOUSE_DB_USER` / `WAREHOUSE_DB_PASSWORD` | Runtime DML role, `warehouse_runtime` for the project cluster. |

## Scope Model

Assign a role globally, to one tenant, or to one warehouse. The warehouse assignment enforces the warehouse's actual company and tenant. A warehouse-level read permission allows navigation to its ancestors and exposes only assigned warehouses. Writes to ancestor records require the relevant ancestor permission. Root catalog creation and deletion use a global write grant. Identity administration requires a global `iam.manage` grant. Permission codes are defined in Flyway and can be assigned to custom roles. Built-in role definitions are fixed.

V3 creates `iam.user_profile`, `role_master`, `permission_master`, `user_role`, `role_permission`, `user_tenant`, `user_warehouse`, and `service_account`. Phase 12 adds service-account binding through the Integrator. A global IAM administrator binds a configured Keycloak service subject and client ID to the warehouse's intake role. The API rechecks the authorized party, profile and scoped grants for each request. See the [service identity configuration](operations.md#integration-and-authorization).

## API

Catalog and IAM routes require `Authorization: Bearer <access_token>`. Health remains public. Anonymous and invalid credentials receive `401`. A signed-in identity without a matching application grant receives `403`.

| Method and path | Purpose |
| --- | --- |
| `GET /api/v1/me` | Own active profile and effective permission scopes. |
| `GET /api/v1/me/warehouses` | Paginated warehouse choices filtered by catalog read access. |
| `GET, POST /api/v1/iam/users` | List users and bind a Keycloak subject to a profile. |
| `PUT /api/v1/iam/users/{id}` | Change display name or enabled status. |
| `GET, POST /api/v1/iam/roles` | List and create role definitions. GET uses `page` and `size` and accepts a case-insensitive literal code or name search in `q`. |
| `PUT /api/v1/iam/roles/{id}` | Edit a custom role's name and permissions. |
| `GET /api/v1/iam/permissions` | List the stable permission vocabulary. |
| `GET, POST /api/v1/iam/users/{id}/grants` | List or grant a role at its declared scope. |
| `DELETE /api/v1/iam/users/{id}/grants/{grantId}` | Revoke a grant and clean up unused memberships. |
| `GET /api/v1/audit/events` | Read visible business events. Accepts a warehouse filter and standard pagination. For master item history, supply `tenantId` and `masterItemId` and an optional `warehouseId`. |
| `GET /api/v1/audit/security` | Read authentication and authorization events with global audit permission. |

Catalog item reads and writes return an `ETag` and a string `version`. Supply the revision as `If-Match` on updates. The API returns `428` when it is missing and `412` when it is stale. See the [catalog API](enterprise-foundation.md) for existing paths.

## Audit and Verification

V4 creates `audit.audit_event`, `audit.entity_change`, and `audit.security_event`. Successful catalog and IAM changes persist an actor, action, entity, timestamp, scopes, and server-generated `X-Correlation-ID` in the same transaction as the change. Snapshots contain explicit business fields. Credentials and bearer headers are excluded. Stored scope IDs preserve history after deletes. User-facing security events contain reason categories and the correlation ID. V5 grants the runtime account read and append privileges on audit tables and reserves modification, schema changes, and Flyway history for the owner.

Use a separate Keycloak test realm, for example `warehouseos-test`, and provision test identities there. The browser client can use a copy of the development realm configuration with the test realm name. Configure the backend issuer and corresponding frontend realm before starting either process.

- Start PostgreSQL with `-TestDatabase` and set `WAREHOUSE_TEST_POSTGRES=true`. The JVM verifies the loopback test database URL before Flyway runs. Bootstrap the administrator in the test database using the test issuer.
- For authenticated HTTP tests, supply real Keycloak access tokens via `WAREHOUSE_TEST_ADMIN_TOKEN` and `WAREHOUSE_TEST_VIEWER_TOKEN`. Obtain the tokens from browser sign-ins in the test realm. The viewer scenario binds the viewer's subject and assigns access through the IAM API. Supply an already expired access token from that realm through `WAREHOUSE_TEST_EXPIRED_TOKEN`. Supply an otherwise valid token for a different audience and one from a separate realm through `WAREHOUSE_TEST_OTHER_AUDIENCE_TOKEN` and `WAREHOUSE_TEST_OTHER_ISSUER_TOKEN`. Use masked terminal input and keep tokens out of files, output, and chat.
- Run `.\mvnw.cmd verify`. Missing Keycloak fixtures cause those tests to skip. Standalone, JWT claim, PostgreSQL privilege, and direct service tests run independently.
- Start the packaged backend against the same test database and start Vite. Set `WAREHOUSE_E2E_URL`, `WAREHOUSE_E2E_USERNAME`, and `WAREHOUSE_E2E_PASSWORD` for the test administrator. Supply the viewer's identity and credentials through `WAREHOUSE_E2E_VIEWER_SUBJECT`, `WAREHOUSE_E2E_VIEWER_USERNAME`, and `WAREHOUSE_E2E_VIEWER_PASSWORD`. Use `WAREHOUSE_E2E_ONBOARDING_SUBJECT` for a separate Keycloak identity used by the enrollment screen.
- Set the test browser client's access-token lifetime to 26 seconds and enable `WAREHOUSE_E2E_VERIFY_REFRESH=true` to exercise refresh and logout. Supply the longer-lived administrator token used by the HTTP tests for API fixture creation and cleanup. Run `npm.cmd run test:e2e`. The suite checks the authenticated session's database before any fixture writes. Credential-bearing traces, screenshots, and videos are disabled.

Local verification is not a shared deployment approval. Use HTTPS, managed IdP/DB secrets, and a deployment-specific permission, migration, and audit retention design for shared environments.
