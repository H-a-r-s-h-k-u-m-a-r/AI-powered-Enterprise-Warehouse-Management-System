# WarehouseOS Development Status

**Last verified:** 2026-11-25, IST

**Checkout:** `main` working tree. Git is initialized. The checkout has no commits or configured remote.

**Current milestone:** Phase 3 Enterprise Foundation is verified for local development.

## Completion

**33% verified overall** from 8 completed capability groups out of 24. Each group has equal weight. The three partially completed groups and 13 pending groups receive zero credit until their stated scope is implemented and verified. This measures verified capability coverage across the project roadmap.

| ID | Capability group | Status | Evidence or remaining scope |
| --- | --- | --- | --- |
| 01 | Windows workspace and build setup | Completed | Git, Java 21, Maven Wrapper, Node, and the project build commands work locally. |
| 02 | Spring Boot startup and health | Completed | Standalone and PostgreSQL profiles start. HTTP health checks pass. |
| 03 | PostgreSQL and Flyway setup | Completed | Workspace cluster, separate development and test databases, and V1/V2 migration history verified. |
| 04 | Tenant and company catalog | Completed | Local CRUD, parent constraints, and company code uniqueness verified. |
| 05 | Warehouse, zone, and location catalog | Completed | Local CRUD, scoped codes, and warehouse/zone integrity verified. |
| 06 | Catalog API contract | Completed | HTTP status codes, field validation, pagination, and conflict responses verified. |
| 07 | React catalog administration | Completed | Five catalog views use the real APIs through Vite. Browser workflows pass. |
| 08 | Local automated verification | Completed | Backend integration suite, frontend build, and browser suite run against the local stack. |
| 09 | Item and trading partner master data | Partial | The `master` schema exists. SKU, unit-of-measure, and partner tables and workflows are pending. |
| 10 | Warehouse configuration and policies | Partial | The `config` schema exists. Policy data and rule evaluation are pending. |
| 11 | Operational and security audit trail | Partial | The `audit` schema exists. Actor-attributed audit records, APIs, and review screens are pending. |
| 12 | Identity and access management | Pending | Sign-in, identity provider integration, and tenant and warehouse permissions. |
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
├── .gitattributes
├── .gitignore
├── AGENTS.md
├── DEVELOPMENT_STATUS.md
├── README.md
├── backend/
│   ├── .mvn/wrapper/maven-wrapper.properties
│   ├── mvnw, mvnw.cmd, pom.xml
│   └── src/
│       ├── main/
│       │   ├── java/com/warehouseos/
│       │   │   ├── WarehouseOsApplication.java
│       │   │   ├── tenant/       tenant and company entities, repositories, service, controller
│       │   │   ├── facility/     warehouse, zone, and location entities, repositories, service, controller
│       │   │   └── foundation/   shared catalog DTOs, pagination, validation, and REST errors
│       │   └── resources/
│       │       ├── application.yml, application-local.yml, application-standalone.yml
│       │       └── db/migration/  V1 and V2 SQL
│       └── test/java/com/warehouseos/
│           ├── EnterpriseFoundationTest.java
│           ├── HealthEndpointTest.java
│           └── LocalPostgresTest.java
├── frontend/
│   ├── src/                     App.tsx, catalog.ts, main.tsx, styles.css
│   ├── e2e/foundation.spec.mjs
│   ├── index.html, tsconfig.json, vite.config.ts, playwright.config.mjs
│   └── package.json, package-lock.json
├── database/                    local-postgres.ps1, README.md
├── docs/                        architecture.md, development-progress.md, enterprise-foundation.md
├── ai-engine/                   README.md
└── infrastructure/              README.md
```

Git metadata and generated directories such as `.local/`, `backend/target/`, `frontend/node_modules/`, `frontend/dist/`, and browser test output are omitted from the source tree.

## Database and Migrations

Read-only PostgreSQL metadata checks confirmed the same six project schemas, five catalog tables, and Flyway history table in `warehouse_os` and `warehouse_os_test`.

| Schema | Implemented tables | Status |
| --- | --- | --- |
| `tenant` | `tenant_master`, `company_master` | Company references tenant. Tenant codes are globally unique and company codes are unique per tenant. |
| `facility` | `warehouse_master`, `warehouse_zone`, `location_master` | Warehouses reference companies. Zones reference warehouses. A composite key requires each location's zone to belong to that warehouse. Codes are unique per company for warehouses and per warehouse for zones and locations. |
| `master` | None | Reserved for master data. |
| `config` | None | Reserved for configuration and policies. |
| `audit` | None | Reserved for audit events. |
| `warehouseos_meta` | `flyway_schema_history` | Flyway metadata. Both numbered migrations report success in both databases. |

- [V1 — Create foundation schemas](backend/src/main/resources/db/migration/V1__create_foundation_schemas.sql) creates `tenant` and `facility`.
- [V2 — Create enterprise catalog](backend/src/main/resources/db/migration/V2__create_enterprise_catalog.sql) adds the three reserved schemas and five tables with generated IDs, required names, code checks, scoped uniqueness, and restricted parent deletion. An index supports location listing within a warehouse and zone.
- The audit validated the existing Flyway histories and ran Hibernate schema validation. The Phase 3 milestone also verified the original V1-to-V2 development upgrade.

## REST API Inventory

Each listed catalog collection supports `GET` (page) and `POST` (create). Append `/{id}` for `GET` (detail), `PUT` (update), and `DELETE`. The 25 catalog method-and-path combinations are exercised across the backend HTTP and browser suites. Catalog routes require the `local` Spring profile.

| Resource | Collection path | Verification |
| --- | --- | --- |
| Tenants | `/api/v1/tenants` | Browser list and create. Backend item read, update, and delete, plus request and pagination validation. |
| Companies | `/api/v1/tenants/{tenantId}/companies` | Backend CRUD, ordered paging, duplicate handling, and wrong-tenant scope rejection. Browser list and create. |
| Warehouses | `/api/v1/companies/{companyId}/warehouses` | Backend writes and detail read. Browser list, create, and next/previous pagination. |
| Zones | `/api/v1/warehouses/{warehouseId}/zones` | Backend writes, detail read, and deletion restriction. Browser list and create. |
| Locations | `/api/v1/warehouses/{warehouseId}/zones/{zoneId}/locations` | Backend CRUD, invalid scope, duplicate codes, and composite foreign key. Browser list, create, field error, edit, and delete. |
| Health | `GET /actuator/health` | Standalone and PostgreSQL tests, plus a packaged-backend HTTP 200 check. |
| Availability | `GET /actuator/health/liveness` and `GET /actuator/health/readiness` | Both returned HTTP 200 and `UP` on the packaged backend. Failure behavior and database-aware readiness policy remain unverified. |

Tests cover `201` and `Location` headers, `204` deletes, bounded pagination ordered by code and ID, and `400`, `404`, and `409` responses for representative failures. The [API reference](docs/enterprise-foundation.md) gives the contract.

## Frontend and Integration

| View | Status | Browser evidence |
| --- | --- | --- |
| Tenants | Live catalog view | Displayed the list, created a tenant, and opened its companies. |
| Companies | Live tenant-scoped view | Created a company and opened its warehouses. |
| Warehouses | Live company-scoped view | Created a warehouse and moved between server-backed pages with 21 test records. |
| Zones | Live warehouse-scoped view | Created a zone and opened its locations. |
| Locations | Live zone-scoped view | Viewed validation, created and edited a location, and deleted it at a mobile viewport. |

The views share one React application and editor. The Vite development proxy routes health and catalog requests to the packaged backend. Browser verification used real PostgreSQL data with generated fixtures, and the test catalog contained zero tenants after cleanup. Authentication, dashboard, operational, and Copilot views are pending. Production hosting and routing remain unverified.

## Automated Verification

Fresh run on Windows with 7.6 GiB reported RAM, Git 2.49.0, Java 21, Node 22.14.0, npm 10.9.2, PostgreSQL 18.4, and installed Microsoft Edge.

| Command or check | Result | Scope |
| --- | --- | --- |
| `.\mvnw.cmd verify` with `WAREHOUSE_TEST_POSTGRES=true` | **8 passed**, 0 failed, 0 skipped. Executable JAR built. | Enterprise Foundation HTTP/database tests (3), standalone health and endpoint exposure (3), and PostgreSQL migrations and health (2). Used the workspace Maven cache in offline mode. |
| `npm.cmd run build` | **Passed** | TypeScript check and Vite production bundle. |
| `npm.cmd run test:e2e` | **2 passed**, 0 failed. | Edge with one worker, a Vite server, the packaged Spring Boot backend, and the isolated PostgreSQL test database. |
| Packaged backend health smoke test | **Passed** | All three health URLs returned HTTP 200 and status `UP`. |
| Read-only PostgreSQL metadata checks | **Passed** | Both databases had V1 and V2 recorded as successful, the expected tables and schemas, and the expected application-role flags. |

The audit stopped the services it started. The [README](README.md#5-run-the-postgresql-and-browser-tests) has the reproduction steps. A coverage report, dependency vulnerability scan, load test, and browser runs beyond Edge were outside this verification run.

## Security

| Control | Implementation and verification |
| --- | --- |
| Local exposure | Backend and Vite default to loopback. Catalog controllers are enabled only under `local`. The standalone HTTP suite verifies catalog and environment endpoints return `404` and that health details are hidden. |
| PostgreSQL access | The project cluster uses loopback and SCRAM password authentication. The Windows bootstrap encrypts generated credentials for the current account. Read-only checks confirmed `warehouse_app` has no superuser, create-database, or create-role privilege. |
| Relational scope and input validation | Parent scopes and database constraints are implemented. Tests reject a wrong tenant scope, a mismatched warehouse and zone, malformed input, duplicate codes, and deletion of a record with children. |
| Identity and tenant isolation | Pending. The local admin API has no sign-in, token validation, actor-based permissions, or database row-level security. The tested scope checks validate relationships. |
| Shared environment hardening | Pending. Separate runtime and migration DB roles, transport security, and an actor-attributed audit trail are unimplemented. The local role owns both project databases for development. |

## Bugs and Technical Debt

| Finding | Status and impact |
| --- | --- |
| Windows JAR locking | Previously reproduced when a running JVM held the packaged file during a rebuild. The fresh audit build passed after the earlier cleanup. Stop the running backend before rebuilding. |
| Catalog navigation lives in React state | Source-confirmed. Refresh resets the hierarchy to Tenants. Addressable admin routes and back/forward navigation coverage are pending. |
| Concurrent edits | Source-confirmed. Updates have no version or conditional-write check. A stale edit can overwrite a newer edit. |
| Test isolation guard | The mutating backend suite checks the database name. Playwright trusts the configured Vite URL, so its real writes depend on following the test database setup instructions. |
| Test infrastructure | CI, separate frontend unit coverage, and a coverage gate are pending. Maven reports a Mockito dynamic-agent warning on Java 21 in the otherwise passing suite. |
| Source-control baseline | Git has no first commit or remote. There is no revision to pin for team reproduction. |

No application test failed during this audit. The README's incorrect local cluster path was corrected to `.local\postgres-dev`.

## Architecture Alignment

- The package-based Spring Boot modular monolith, PostgreSQL schema ownership, Flyway, and React TypeScript match the current [architecture plan](docs/architecture.md).
- The catalog uses nested collection paths to represent parent scopes where early planning used flat company and warehouse collections. The current contract is documented and verified.
- Local PostgreSQL integration tests replace the early Docker/Testcontainers setup. The React admin uses plain CSS and a Vite development proxy. These are local delivery choices.
- Shared identity, actor-scoped access, audit events, and production service boundaries remain open architecture obligations. Kafka, Redis, AI runtime, and database diagnostics are deferred to their dependent workflows. `ai-engine/` and `infrastructure/` currently contain documentation only.

## Blockers and Next Milestone

- **Local development:** No current blocker. The existing checkout builds and passes the tested workflows.
- **Shared deployment:** Blocked on identity and enforced tenant and warehouse permissions, audit events, scoped database roles, and shared deployment configuration.
- **Next milestone:** Phase 4, Identity, Warehouse Access, and Audit. Add authenticated principals and warehouse assignments, enforce permissions across the catalog API, and record actor-attributed mutations. Verify anonymous, permitted, and cross-scope requests against PostgreSQL, and exercise the authenticated browser path before marking the milestone complete.

## Milestone Maintenance

Update this file before closing every development milestone. Rerun the relevant build and test commands, record the date, environment, results, and verification limits, and revise the affected inventory, security, debt, blockers, and next milestone. Keep capability IDs stable and recalculate completion from verified groups. Record and explain any change to the denominator.
