# Development progress

## Initialization

- Git repository, JDK 21 Maven Wrapper build, and Spring Boot health endpoint.
- React and TypeScript frontend with Vite, plus persistent local PostgreSQL with Flyway.
- Verified the existing Maven tests and frontend build before starting Phase 3.

## Phase 3 — Enterprise Foundation

- PostgreSQL schemas and versioned catalog migration for tenant, company, warehouse, zone, and location.
- JPA repositories and transactional catalog services with scoped CRUD, pagination, validation, and problem responses.
- React administration connected to the real API, with parent navigation, editing, protected deletion, and pagination.
- PostgreSQL-backed integration tests and single-worker Edge or Chrome tests using the separate warehouse test database.

## Phase 3 verification

- Maven packaged the backend and passed all eight tests, covering API, database constraints, migration history, and health.
- The React TypeScript production build and both Edge browser tests passed. The browser tests exercised the hierarchy, validation, editing and deletion, and warehouse pagination through the real APIs.
- Flyway applied V1 and V2 to the new test database and upgraded the existing development database from V1 to V2. The development catalog returned HTTP 200.

## Phase 4 — Identity, Warehouse Access, and Audit

- Created the initial local commit after rerunning the complete Phase 3 build and test baseline.
- Applied V3–V5 to the test database for IAM, audit history, optimistic locking, and restricted runtime grants.
- Verified the official Keycloak 26.8.2 ZIP, imported the WarehouseOS realm, and checked loopback OIDC discovery and RSA keys on Java 21.
- Accepted Phase 4 with 18 backend tests and 4 authenticated Edge tests passing without skips. Both builds passed. The Edge suite covered login, refresh, logout, scoped navigation, IAM edits, audit history, and catalog workflows.
- Confirmed test catalog cleanup and left the development database unchanged. The capability ledger advanced to 10 of 24 verified groups, or 42%.

## Phase 5 — Enterprise Master Data

- Added 15 master tables in V6–V10, with tenant and warehouse foreign keys, exact decimals, lifecycle state and revision-checked writes.
- Connected protected React pages and item detail sections to the master data APIs. Added actor-attributed history and deterministic quality checks for units, packaging, dimensions and warehouse assignments.
- Passed 24 Maven tests, including the V2–V10 upgrade in a disposable PostgreSQL database. Passed the frontend production build and all five authenticated Edge tests without failures or skips. The normal development database was left untouched.
- The verified ledger is 11 of 24 groups, or 46%. The next planned milestone is inbound receiving and putaway.

## Phase 6 — Inbound Receiving and Putaway

- V11–V17 add PO/ASN planning, docks, versioned warehouse policies, operating locations, receiving, foundational inventory, quality, task execution, and a durable event outbox.
- Authenticated React screens cover the inbound workspace, RF receiving and putaway, stock views, and the Inbound Planner's deterministic findings.
- Passed 32 backend tests, the TypeScript/Vite production build, and all six authenticated Edge tests without skips. The disposable V2–V17 upgrade preserved seeded catalog records. The development database remained at V2.
- The verified ledger is 12 of 24 groups, or 50%. Inventory and warehouse policy management remain partial. Full inventory management is the next planned milestone.

## Planned

- Production identity configuration, monitoring, and warehouse policies.
- Operational workflows, then the Copilot and database-aware incident resolution over approved diagnostics and recovery APIs.
