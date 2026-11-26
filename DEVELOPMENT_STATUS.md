# WarehouseOS Development Status

**Last checked:** 2026-11-26, IST

**Checkout:** `main`. Initial local commit `c048e00` records the verified Phase 3 baseline. Phase 4 acceptance is recorded locally. No remote is configured.

**Current milestone:** Phase 4 Identity, Warehouse Access, and Audit is complete for local development.

## Completion

**42% verified**, with 10 of 24 equal-weight capability groups completed (41.7%, rounded). Two groups are partial and 12 are pending. Phase 4 adds verified audit and identity capabilities to the eight previously completed groups.

| ID | Capability group | Status | Evidence or remaining scope |
| --- | --- | --- | --- |
| 01 | Windows workspace and build setup | Completed | Git, Java 21, Maven Wrapper, Node, and local builds verified. |
| 02 | Spring Boot startup and health | Completed | Standalone and PostgreSQL profiles passed health checks. |
| 03 | PostgreSQL and Flyway setup | Completed | V1–V2 verified in development. V3–V5 applied to the isolated test database and runtime/owner grants verified. |
| 04 | Tenant and company catalog | Completed | Signed-token CRUD, conditional writes, and audit snapshots passed on PostgreSQL. |
| 05 | Warehouse, zone, and location catalog | Completed | Authenticated CRUD, warehouse-scoped filtering, selection, and cross-scope denial passed. |
| 06 | Catalog API contract | Completed | Signed bearer authentication, paging, validation, restricted deletes, and stale-update rejection passed. |
| 07 | React catalog administration | Completed | Real Keycloak login and protected routes, warehouse picker, management controls, and catalog regression passed in Edge. |
| 08 | Local automated verification | Completed | 18 backend tests and 4 authenticated Edge tests passed with zero skips. Both builds passed. |
| 09 | Item and trading partner master data | Partial | The `master` schema exists. SKU, unit-of-measure, and partner tables and workflows are pending. |
| 10 | Warehouse configuration and policies | Partial | The `config` schema exists. Policy data and rule evaluation are pending. |
| 11 | Operational and security audit trail | Completed | Catalog and IAM mutations, actor-attributed denials, before/after values, correlations, history UI, and restricted runtime grants are verified. |
| 12 | Identity and access management | Completed | Live Keycloak discovery, signed tokens, PKCE login, refresh and logout, scoped permissions, revocation, and IAM screens passed. |
| 13 | Inbound and putaway | Pending | Receiving, verification, and directed putaway workflows. |
| 14 | Inventory | Pending | Balances, movement ledger, counting, and reconciliation. |
| 15 | Outbound order management | Pending | Order intake, lifecycle, and release eligibility. |
| 16 | Waves and allocation | Pending | Planning, allocation, execution state, and exceptions. |
| 17 | Picking and packing | Pending | Task execution, confirmation, and packing workflows. |
| 18 | Loading and shipping | Pending | Load closure, dispatch, and shipment confirmation. |
| 19 | Integrations and scheduled jobs | Pending | External messages, processing history, retries, and job operations. |
| 20 | AI Copilot | Pending | Chat, approved tool calls, navigation suggestions, and contextual AI columns. |
| 21 | Database-aware incident investigation | Pending | Data dictionary, scoped diagnostic views, evidence gathering, and incident explanations. |
| 22 | Approved incident recovery | Pending | Authorization, approval, execution, and auditing for recovery actions. |
| 23 | Production operations | Pending | Monitoring, logs, backup and restore, and operational runbooks. |
| 24 | CI/CD and deployment | Pending | Shared build pipeline, deployment configuration, and managed runtime environments. |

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
│       │   └── audit/        correlation, transactional writes, and history reads
│       ├── main/resources/  profile configuration and db/migration (V1–V5)
│       └── test/java/com/warehouseos/
│           ├── CatalogPolicyPostgresTest.java, EnterpriseFoundationTest.java
│           ├── HealthEndpointTest.java, LocalPostgresTest.java, PostgresTestDatabase.java
│           └── iam/JwtClaimsTest.java
├── frontend/
│   ├── src/                 shell, catalog, auth, IAM, warehouse and audit views, styles
│   ├── e2e/foundation.spec.mjs
│   └── package manifests, Vite, TypeScript, and Playwright configuration
├── database/                local-postgres.ps1, bootstrap-identity.ps1, README.md
├── docs/                    architecture, catalog API, identity and audit, progress
├── ai-engine/               README.md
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
| `master`, `config` | Reserved schemas. |
| `warehouseos_meta` | `flyway_schema_history`. |

- [V1](backend/src/main/resources/db/migration/V1__create_foundation_schemas.sql) creates tenant and facility schemas. [V2](backend/src/main/resources/db/migration/V2__create_enterprise_catalog.sql) adds the first catalog and reserved schemas. Both files are unchanged from the baseline.
- [V3](backend/src/main/resources/db/migration/V3__identity_and_scoped_roles.sql) adds IAM, scoped foreign keys, built-in roles, and permission vocabulary for the catalog and future WMS/AI modules.
- [V4](backend/src/main/resources/db/migration/V4__audit_and_catalog_revisions.sql) adds audit tables and catalog revisions. [V5](backend/src/main/resources/db/migration/V5__runtime_privileges.sql) separates Flyway owner privileges from runtime table grants.
- The existing `warehouse_os_test` database upgraded from V2 to V5. Hibernate schema validation and migration history checks passed. The Phase 4 verification used the test database and left the development database at its last verified migration state.

## REST APIs and Frontend

The 25 existing catalog method-and-path combinations remain in [the catalog API](docs/enterprise-foundation.md). New `PUT` requests require `If-Match`. Missing conditions return `428` and stale revisions return `412`. Anonymous catalog, IAM, and audit routes returned `401`. Health stays public.

The [identity and audit API reference](docs/identity-and-audit.md#api) lists session and warehouse choices, user and role management, grant operations, permission vocabulary, and audit reads. Direct PostgreSQL tests and real signed-token tests verified access rules, disable/re-enable, live grant revocation, and correlated audit records.

| Frontend area | Current integration |
| --- | --- |
| Tenants, companies, warehouses, zones, locations | Verified authenticated navigation, create/edit/delete, validation feedback, pagination, and conditional saves. |
| Login and logout | Edge completed PKCE login and refresh. Logout protected routes and Keycloak rejected the old refresh token. |
| Warehouse selection | Edge opened a warehouse-filtered catalog. The viewer saw the assigned warehouse only and could not open another warehouse's URL. |
| Users, roles, permissions | Edge bound and edited a Keycloak subject, created a scoped custom role, edited permissions, and granted a warehouse role. Disable and revocation were verified through the signed-token HTTP suite. |
| Audit history | Edge read the correlated role update and its before/after values, and opened the security history. |

## Automated Verification

| Check | Actual outcome |
| --- | --- |
| Phase 3 baseline re-run before commit | Maven packaged successfully, 8 backend tests and 2 Edge browser tests passed, and the frontend production build passed. |
| Phase 4 `.\mvnw.cmd verify` with PostgreSQL and real Keycloak tokens | Build passed. **18 passed, 0 skipped, 0 failed**. Passed standalone health (3), PostgreSQL HTTP/migration/privileges (3), database-backed policy and IAM (3), JWT claim rules (1), and signed-token HTTP acceptance (8). |
| Runtime-only packaged backend | Started on the migrated test database with Flyway disabled and the migration credential variables removed. Health returned `UP` and an anonymous catalog request returned `401`. |
| Keycloak discovery and JWKS | **Passed**. Keycloak 26.8.2 ran on Java 21 at `127.0.0.1:8180` with a 512 MB heap cap. The official ZIP's SHA-256 matched the release digest. The WarehouseOS realm and isolated fixtures returned the expected OIDC metadata and RSA signing keys. |
| Phase 4 `npm.cmd run build` | **Passed**. TypeScript and Vite bundled the protected client. |
| Phase 4 `npm.cmd run test:e2e` | **4 passed, 0 skipped, 0 failed, 0 flaky** on Edge with one worker. Included PKCE login, refresh, logout, protected routes, catalog workflows, warehouse filtering, IAM management, and audit history. |

The direct service tests use real PostgreSQL with rolled-back fixtures. Signed-token HTTP fixtures came from Keycloak authorization-code exchanges with PKCE. The API rejected anonymous, malformed, tampered, expired, wrong-audience, and wrong-issuer tokens. A final read-only check found zero acceptance catalog tenants in the test database and confirmed migration versions V1–V5 there and V1–V2 in the unchanged development database.

## Security and Technical Debt

- Catalog paths require an authenticated access token plus a persisted scope grant. Signed-token and browser tests exercised restricted writes, stale updates, and cross-tenant and cross-warehouse access. The API rechecks disabled profiles and revoked grants on subsequent requests.
- Business mutations and before/after snapshots share a transaction. The runtime account has append/read access to audit storage and lacks modification and migration-history access. Rejected anonymous attempts record a server-generated correlation ID. Passwords and bearer headers are excluded from audit inputs.
- The browser uses memory-only Keycloak tokens, PKCE, and protected routes. Test guards require the dedicated database before Spring migrations and check the authenticated session's database before Playwright fixture writes. Browser trace, screenshot, and video capture are disabled for credential-bearing tests.
- Logout ends the browser session and revokes its refresh token. An issued access token remains valid until expiry, subject to database authorization on every request. Action visibility refreshes on sign-in or page reload.
- Single-user tooling still uses a fixed localhost PostgreSQL role name. Shared production deployment needs managed secrets, HTTPS, migration orchestration, and retention policies. Service-account provisioning and its live client-credentials acceptance are open.
- Windows JAR locking remains a developer environment constraint if the running backend holds the executable. CI, a coverage gate, and production deployment remain pending. Maven still prints a Mockito dynamic-agent warning on Java 21.

## Architecture and Next Milestone

Phase 4 keeps the Spring Boot modular monolith, schema ownership, and React TypeScript architecture. IAM grants live in PostgreSQL. Keycloak owns authentication and signing keys. The local setup uses the ZIP distribution and a workspace PostgreSQL cluster. It introduces no Docker dependency or application credential store. Catalog navigation now has URL-backed scope state. Early flat endpoint paths remain superseded by the verified parent-relative catalog design.

**Current blocker:** None for Phase 4 local acceptance. The verified Keycloak ZIP, generated test identities, and Windows-encrypted credentials are in the ignored workspace directory. PostgreSQL, Keycloak, Vite, and Spring Boot were stopped after acceptance.

**Next milestone:** Phase 5 master data management. The [Keycloak setup and verification guide](docs/identity-and-audit.md) describes the accepted local stack. Shared deployment still requires the hardening listed above.

## Milestone Maintenance

Update this file before closing each milestone. Rerun relevant build and test commands and record the date, environment, results, and verification limits. Keep capability IDs stable and recalculate completion from verified groups. Record and explain changes to the denominator.
