# WarehouseOS Development Status

**Last checked:** 2026-11-26, IST

**Checkout:** `main`. Local commits `c048e00` and `cda486d` record the Phase 3 and Phase 4 baselines. No remote is configured.

**Current milestone:** Phase 7 Enterprise Inventory Management accepted for local development. Phase 6 is recorded at `3304028`.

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

**54% verified**, rounded from 13 of 24 equal-weight capability groups. Two groups are partial and nine are pending. Partial groups contribute zero to the completion percentage.

| ID | Capability group | Status | Evidence or remaining scope |
| --- | --- | --- | --- |
| 01 | Windows workspace and build setup | Completed | Git, Java 21, Maven Wrapper, Node, and local builds verified. |
| 02 | Spring Boot startup and health | Completed | Standalone and PostgreSQL profiles passed health checks. |
| 03 | PostgreSQL and Flyway setup | Completed | V1–V2 verified in development. V3–V5 applied to the isolated test database and runtime/owner grants verified. |
| 04 | Tenant and company catalog | Completed | Signed-token CRUD, conditional writes, and audit snapshots passed on PostgreSQL. |
| 05 | Warehouse, zone, and location catalog | Completed | Authenticated CRUD, warehouse-scoped filtering, selection, and cross-scope denial passed. |
| 06 | Catalog API contract | Completed | Signed bearer authentication, paging, validation, restricted deletes, and stale-update rejection passed. |
| 07 | React catalog administration | Completed | Real Keycloak login and protected routes, warehouse picker, management controls, and catalog regression passed in Edge. |
| 08 | Local automated verification | Completed | 39 backend tests and six authenticated Edge tests passed with zero skips. Both builds passed. |
| 09 | Item and trading partner master data | Completed | All 15 master tables and APIs, scoped controls, browser maintenance, history, and deterministic quality checks verified. |
| 10 | Warehouse configuration and policies | Partial | Versioned inbound policies and operating location profiles passed integration tests. Warehouse-wide policy management remains pending. |
| 11 | Operational and security audit trail | Completed | Catalog and IAM mutations, actor-attributed denials, before/after values, correlations, history UI, and restricted runtime grants are verified. |
| 12 | Identity and access management | Completed | Live Keycloak discovery, signed tokens, PKCE login, refresh and logout, scoped permissions, revocation, and IAM screens passed. |
| 13 | Inbound and putaway | Completed | PO/ASN planning, dock and shipment transitions, idempotent receiving, quarantine, capacity reservations, RF task execution, audit and outbox verified. |
| 14 | Inventory | Completed | Live tests verified the ledger, reservations, adjustments, holds, movements, counts, reconciliation, aging, expiry and diagnostics. Edge verified permission controls and end-to-end inventory workflows. |
| 15 | Outbound order management | Pending | Order intake, lifecycle, and release eligibility. |
| 16 | Waves and allocation | Pending | Planning, allocation, execution state, and exceptions. |
| 17 | Picking and packing | Pending | Task execution, confirmation, and packing workflows. |
| 18 | Loading and shipping | Pending | Load closure, dispatch, and shipment confirmation. |
| 19 | Integrations and scheduled jobs | Pending | External messages, processing history, retries, and job operations. |
| 20 | AI Copilot | Pending | Chat, approved tool calls, navigation suggestions, and contextual AI columns. |
| 21 | Database-aware incident investigation | Partial | Inventory and inbound data dictionaries, scoped findings, and evidence are available. Cross-domain evidence gathering and incident explanations remain pending. |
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
│       │   ├── audit/        correlation, transactional writes, and history reads
│       │   ├── master/       item, partner, warehouse settings, and data quality
│       │   ├── inbound/      policies, planning, receiving, quality and putaway
│       │   └── inventory/    stock ledger, availability, operations, counting and reconciliation
│       ├── main/resources/  profile configuration and db/migration (V1–V24)
│       └── test/java/com/warehouseos/
│           ├── CatalogPolicyPostgresTest.java, EnterpriseFoundationTest.java
│           ├── HealthEndpointTest.java, LocalPostgresTest.java, PostgresTestDatabase.java
│           ├── MasterMigrationUpgradeTest.java, InboundAcceptanceTest.java
│           └── iam/JwtClaimsTest.java
├── frontend/
│   ├── src/                 shell, catalog, IAM, warehouse, audit, master data, inbound and inventory
│   ├── e2e/foundation.spec.mjs
│   └── package manifests, Vite, TypeScript, and Playwright configuration
├── database/                local PostgreSQL, identity bootstrap, test fixture cleanup
├── docs/                    architecture, API references, OpenAPI, metadata, progress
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
| `master` | `item_master`, `item_category`, `item_uom`, `item_packaging`, `item_dimension`, `item_barcode`, `item_warehouse`, `item_storage_rule`, `supplier_master`, `customer_master`, `store_master`, `carrier_master`, `address_master`, `route_master`, `reason_code`. |
| `config` | `operating_warehouse`, `receiving_policy`, `location_profile`. |
| `inbound` | PO and ASN headers, lines, schedules and containers, appointments, shipments, receipts, receipt exceptions and confirmations, and the diagnostic fact view. |
| `inventory` | Shared balances, transactions, LPNs, lots, serials, inventory policies and status definitions. Reservations and demand references, hold and reservation history, adjustments, movements and transfer drafts, count plans and physical sessions, snapshots and reconciliation. Position, aging, expiry and diagnostic views. |
| `quality` | Inspection requests and immutable results. |
| `putaway`, `task` | Strategy, zone rules, request, candidate, assignment, confirmation, exception and work-task state history. |
| `event` | Durable outbox and scoped idempotency keys. |
| `warehouseos_meta` | `flyway_schema_history`. |

- [V1](backend/src/main/resources/db/migration/V1__create_foundation_schemas.sql) creates tenant and facility schemas. [V2](backend/src/main/resources/db/migration/V2__create_enterprise_catalog.sql) adds the first catalog and reserved schemas. Both files are unchanged from the baseline.
- [V3](backend/src/main/resources/db/migration/V3__identity_and_scoped_roles.sql) adds IAM, scoped foreign keys, built-in roles, and permission vocabulary for the catalog and future WMS/AI modules.
- [V4](backend/src/main/resources/db/migration/V4__audit_and_catalog_revisions.sql) adds audit tables and catalog revisions. [V5](backend/src/main/resources/db/migration/V5__runtime_privileges.sql) separates Flyway owner privileges from runtime table grants.
- [V6](backend/src/main/resources/db/migration/V6__item_master_and_categories.sql), [V7](backend/src/main/resources/db/migration/V7__item_units_packaging_dimensions_barcodes.sql), and [V8](backend/src/main/resources/db/migration/V8__warehouse_item_settings.sql) add item, packaging, and warehouse settings. [V9](backend/src/main/resources/db/migration/V9__trading_partners_addresses_routes.sql) adds trading partners, addresses, and routes. [V10](backend/src/main/resources/db/migration/V10__master_reason_codes.sql) adds reason codes and an audit history index. V1–V5 are unchanged from Phase 4.
- The dedicated V2 upgrade test applied V3–V10 and validated checksums, preserved seeded catalog rows, and confirmed all 15 master tables. The acceptance system runs on `warehouse_os_test`. The normal development database receives the migrations on its next local-profile startup with migration credentials.
- V11–V17 add receiving policies and foundational inventory, PO/ASN planning, docks and shipments, receipt transactions, quality inspections, directed putaway, and diagnostic facts. The disposable database upgrade from V2 through V17 retained the seeded catalog and validated migration checksums.
- V18–V24 add the shared ledger, reservation engine, approvals and holds, movement requests, count locks, snapshot reconciliation, aging and diagnostics. The disposable V2–V24 upgrade preserved seeded catalog rows and validated migration checksums. See the [Inventory data dictionary](docs/inventory.md).

## REST APIs and Frontend

The 25 existing catalog method-and-path combinations remain in [the catalog API](docs/enterprise-foundation.md). New `PUT` requests require `If-Match`. Missing conditions return `428` and stale revisions return `412`. Anonymous catalog, IAM, and audit routes returned `401`. Health stays public.

The [identity and audit API reference](docs/identity-and-audit.md#api) lists session and warehouse choices, user and role management, grant operations, permission vocabulary, and audit reads. Direct PostgreSQL tests and real signed-token tests verified access rules, disable/re-enable, live grant revocation, and correlated audit records.

The [master data API](docs/master-data.md) and [OpenAPI](docs/master-data.openapi.yaml) cover 15 master record collections, scoped pickers, deterministic item quality, and item history filters. Tenant and warehouse IDs are validated before querying records. Integration tests verified revision checks, duplicate keys, lifecycle transitions, and audit snapshots.

The [Inbound API and data dictionary](docs/inbound.md) cover the warehouse scope, PO/ASN imports, dock scheduling, RF receipt scans, stock and quality history, putaway tasks, operating setup and deterministic diagnostics. Mutating routes require the corresponding operation grant, and applicable actions require an idempotency key or current revision.

The [Inventory API and event contract](docs/inventory.md) document the warehouse-scoped ledger and stock projections, operations, CSV and JSON imports, approval gates, aging and expiry, and fixed diagnostic queries. Signed-token tests verified stock rules, workflow state transitions, concurrent writes and scope denial.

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
| Master API specification | OpenAPI YAML parsed successfully. All 34 path definitions and internal references resolved. |

The direct service tests use real PostgreSQL with rolled-back fixtures. Signed-token HTTP fixtures came from Keycloak authorization-code exchanges with PKCE. The API rejected anonymous, malformed, tampered, expired, wrong-audience, and wrong-issuer tokens. A final read-only check found zero acceptance catalog tenants in the test database and confirmed migration versions V1–V5 there and V1–V2 in the unchanged development database.

Phase 5 cleanup confirmed zero acceptance tenants and V1–V10 in the test database. The development database stayed at V2. The verification processes for PostgreSQL, Keycloak, Spring Boot, and Vite were stopped.

Phase 6 cleanup confirmed zero acceptance tenants in the isolated catalog and V1–V17 in its migration history. A read-only check found the development database at V2. The verification processes were stopped. The final acceptance run used a longer lifetime for the dedicated signed-token fixtures after a Windows clock jump. The expired-token check used its short-lived Keycloak client.

Phase 7 acceptance used Java 21, PostgreSQL 18.4, Keycloak 26.8.2, and one Edge worker. Cleanup confirmed zero browser fixture tenants and V24 on the test database. The read-only check confirmed that the development database still had only V1 and V2. Phase 6 migrations V1–V17 retain their original files and checksums. Keycloak, PostgreSQL, Vite and the packaged verification backend were stopped.

## Security and Technical Debt

- Catalog paths require an authenticated access token plus a persisted scope grant. Signed-token and browser tests exercised restricted writes, stale updates, and cross-tenant and cross-warehouse access. The API rechecks disabled profiles and revoked grants on subsequent requests.
- Business mutations and before/after snapshots share a transaction. The runtime account has append/read access to audit storage and lacks modification and migration-history access. Rejected anonymous attempts record a server-generated correlation ID. Passwords and bearer headers are excluded from audit inputs.
- The browser uses memory-only Keycloak tokens, PKCE, and protected routes. Test guards require the dedicated database before Spring migrations and check the authenticated session's database before Playwright fixture writes. Browser trace, screenshot, and video capture are disabled for credential-bearing tests.
- Logout ends the browser session and revokes its refresh token. An issued access token remains valid until expiry, subject to database authorization on every request. Action visibility refreshes on sign-in or page reload.
- Single-user tooling still uses a fixed localhost PostgreSQL role name. Shared production deployment needs managed secrets, HTTPS, migration orchestration, and retention policies. Service-account provisioning and its live client-credentials acceptance are open.
- Master data uses separate item, warehouse, partner and reason-code grants. The runtime can insert and version records and has no physical-delete permission on the master tables. Scoped writes and audit snapshots share a transaction. Address and contact history requires audit access.
- The quality check evaluates records on request. The initial implementation uses substring search with server-side pagination and uses origin and destination addresses for route definitions. Operational scheduling, multi-stop routing, and production-scale search optimization are future work.
- Inbound permissions separately cover planning, receiving, quality, inventory, putaway, and policy changes. Receipt scans and external imports have transactional replay protection. Inventory transactions, confirmations, task histories, and the event outbox are append-only for the runtime role.
- Putaway moves full intake details. Writes serialize per warehouse for local consistency. Production volume benchmarking, integrated scanner hardware validation, and outbox delivery are pending.
- The Inventory workflow supports whole-LPN moves and audited partial splits after receiving. Cross-warehouse transfer posting and in-transit accounting are deferred. Unregistered stock discovered during a physical count requires supervised investigation and receiving. Expired reservations stop consuming availability immediately. Their terminal history is written through an explicit expiry action.
- Windows JAR locking remains a developer environment constraint if the running backend holds the executable. CI, a coverage gate, and production deployment remain pending. Maven still prints a Mockito dynamic-agent warning on Java 21.

## Architecture and Next Milestone

Phase 4 keeps the Spring Boot modular monolith, schema ownership, and React TypeScript architecture. IAM grants live in PostgreSQL. Keycloak owns authentication and signing keys. The local setup uses the ZIP distribution and a workspace PostgreSQL cluster. It introduces no Docker dependency or application credential store. Catalog navigation now has URL-backed scope state. Early flat endpoint paths remain superseded by the verified parent-relative catalog design.

**Current blocker:** None for Phase 7 local acceptance. Keycloak and Windows-encrypted test credentials remain in the ignored workspace directory.

**Next milestone:** Outbound order management. Begin with scoped order intake and release eligibility using the verified availability and reservation engine.

## Milestone Maintenance

Update this file before closing each milestone. Rerun relevant build and test commands and record the date, environment, results, and verification limits. Keep capability IDs stable and recalculate completion from verified groups. Record and explain changes to the denominator.
