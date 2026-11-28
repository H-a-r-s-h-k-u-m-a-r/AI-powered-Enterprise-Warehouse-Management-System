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
- The verified ledger was 12 of 24 groups, or 50%. Inventory and warehouse policy management remained partial. Full inventory management was the next milestone.

## Phase 7 — Enterprise Inventory Management

- V18–V24 centralize the stock ledger and add reservations, approved corrections, holds, whole and split LPN moves, count locks and physical sessions, external snapshot reconciliation, aging and expiry, and scoped diagnostics.
- Inventory uses the same Keycloak identity and warehouse grants as Inbound. The React workspace exposes 16 primary views, scanner forms, linked evidence, and transaction audit history.
- Passed 39 backend tests, the TypeScript/Vite production build, all six authenticated Edge tests, and the bounded diagnostic SQL templates. The isolated V2–V24 upgrade preserved the seeded catalog. The development database remained at V2.
- Progress is 13 of 24 verified capability groups. Outbound order management is next. In-transit accounting and actual RMS integration are deferred.

## Phase 8 — Enterprise Outbound Order Management

- V25–V27 add scoped demand and import records, protected execution quantities, revisioned warehouse policies, durable order events and deterministic diagnostics.
- Outbound orders support seven demand types, manual and external intake, JSON/CSV import, persisted retry evidence, validation, holds, cancellations, splits and backorders. Accepted data retains conversion and destination snapshots. Eligibility uses warehouse-local dates and live inventory availability.
- Passed 47 backend tests, seven authenticated Edge tests, both builds and all three bounded diagnostic SQL templates. The isolated V2–V27 upgrade preserved seeded records. The development database remains at V2.
- Progress is 14 of 24 verified capability groups. Wave planning and allocation are next. Eligibility previews apply no inventory commitments. Transfer execution and live external delivery are deferred.

## Phase 9 — Enterprise Wave Planning and Allocation

- V28–V30 add advisory wave membership, versioned templates and policies, shared-supply allocation plans, shortages and replenishment requirements, controlled release and cancellation, and scoped diagnostics. The existing inventory reservation service and work-task infrastructure own the execution records.
- Release and safe cancellation preserve physical on-hand. Release records, protected outbound counters, pick tasks, audit and outbox events share a transaction. Warehouse-level locking serializes competing operations.
- Passed 56 backend tests, seven authenticated Edge tests, both builds and both bounded diagnostic queries. The disposable V2–V30 upgrade preserved seeded records. The development database remains at V2.
- Progress is 15 of 24 verified groups, or 62.5%. Picking and packing is next. Full replenishment execution, external event delivery and Copilot remain pending.

## Phase 10 — Enterprise Picking and Packing Execution

- V31–V38 add execution tasks, reserved replenishment, RF picking, short-pick recovery, cartonization, physical packing, internal labels, staging, diagnostic evidence and reversible pick confirmations.
- The shared inventory ledger preserves physical on-hand through replenishment, picking, packing and staging. Scoped database functions tie outbound counters to physical movement and confirmation evidence.
- Passed 62 backend tests, seven authenticated Edge tests, both builds and both bounded diagnostic queries. The disposable V2–V38 upgrade preserved seeded records. The development database remains at V2.
- Progress is 16 of 24 verified groups, or 66.7%. Loading and shipping is next. Carrier certification, printer integration, external event delivery, and Copilot remain pending.

## Phase 11 — Enterprise Loading, Shipping and Dispatch

- V39–V45 add scoped shipments, load planning, shared dock occupancy, trailer visits, RF loading and unloading, verification, closures, physical stock deduction, internal documents, dispatch and diagnostics.
- Loading preserves physical stock. Confirmation applies one exact ledger deduction per loaded content balance and commits protected fulfillment, audit and outbox together. Gate departure releases the dock without a further stock posting.
- Passed 62 backend tests, seven authenticated Edge tests, both builds and both bounded SQL queries on 2026-11-28 IST. The seeded V2–V45 upgrade passed. The development database remained at V2, acceptance fixtures were removed and test services stopped.
- Progress is 17 of 24 verified groups, or 70.8%. The next milestone is integrations and scheduled jobs. Carrier delivery, physical printing, route optimization and AI remain pending.

## Phase 12 — Enterprise Console and Integrator

- V46–V51 add warehouse schedules, execution leases and attempts, host heartbeats, scoped health checks and alerts, and structured logs. PostgreSQL persists work and the local Spring scheduler wakes a single worker.
- Inbound registration binds a Keycloak service subject and authorized party. The processor calls existing domain APIs with a separate client-credentials identity. Original messages, masked projections, validation and replay history retain operational evidence.
- Outbound delivery extends the existing outbox. Acknowledgements and stable event identifiers support at-least-once HTTP delivery without rerunning warehouse business operations.
- On 2026-11-28 IST, 67 backend tests, eight authenticated Edge tests, both builds, three bounded diagnostic SQL statements and the seeded V2–V51 upgrade passed. An acknowledged shipment reached a controlled HTTP receiver while physical inventory stayed unchanged. Test fixtures and verification processes were cleaned up. The development database stayed at V2.
- Progress is 18 of 24 verified groups, or 75.0%. AI Copilot is the next milestone. Distributed scheduling and live trading partner connectivity remain unverified.

## Phase 13 — AI Copilot

- V52–V54 add scoped conversations, registered reads, evidence and audit metadata, review-only proposals and revisioned knowledge. The seeded catalog survived an isolated V2–V54 upgrade.
- A loopback FastAPI intent engine produces typed plans. Spring rechecks the signed operator and scope before using one of 18 registered reads. The React sidebar shows the evidence and links to existing workspaces. PostgreSQL English full-text search provides scoped citations because this installation does not expose pgvector.
- Live PostgreSQL and Keycloak passed the targeted tests for chat ownership, scope and tool denial, a real job lookup, read-only recovery proposals, knowledge citations and evidence erasure. The optional Gemini adapter passed simulated response and failure tests. Live provider acceptance is tracked separately.
- On 2026-11-28 IST, all 72 JVM tests and 32 Pytest cases passed. Eight authenticated Edge scenarios passed across the full-suite run and the focused rerun after two selector corrections. The production frontend build and isolated seeded V2–V54 upgrade passed.
- Capability ID 20 remains partial. Verified coverage stays at 18 of 24 groups, or 75.0%. The next acceptance step requires authorized sandbox provider verification or explicit approval to revise the scope.

## Planned

- Production identity configuration, monitoring, and warehouse policies.
- Operational workflows, then the Copilot and database-aware incident resolution over approved diagnostics and recovery APIs.
