# WarehouseOS architecture

## Deployment topology

The public gateway serves the React build on the same HTTPS origin as the Spring API and the application realm's OIDC endpoints. The browser authenticates through Keycloak with PKCE. Spring verifies the public issuer and audience against the identity service's signing keys and checks application grants against PostgreSQL. The application gateway calls FastAPI over an authenticated loopback connection. The PostgreSQL application and identity databases have separate owners. Runtime, diagnostics and migration privileges are distinct.

The temporary Windows demonstration uses the same public routes through Cloudflare and a dedicated loopback stack. The Linux deployment uses persistent PostgreSQL and TLS volumes, with Caddy as the public listener. Flyway runs as a separate release operation. See the [deployment topology and release procedure](deployment.md).

## Enterprise WMS

Deploy one Spring Boot application backed by PostgreSQL. Add Java packages by business capability under `com.warehouseos`, with each module owning its use cases, data access and database schema. Modules communicate through explicit application interfaces and events. Keep stock movements traceable and scope business access by tenant, company and warehouse.

The first business slice is tenant and facility setup. Walk through tenant → company → warehouse → zone → location, including warehouse-scoped access. Add each slice's tables in Flyway alongside its APIs, authorization, and tests.

| Capability | Planned schema and representative tables |
| --- | --- |
| Enterprise foundation | `tenant.tenant_master`, `tenant.company_master`, `tenant.business_unit` |
| Warehouse setup | `facility.warehouse_master`, `facility.warehouse_zone`, `facility.location_master` |
| Identity and access | `iam.user_profile`, `iam.user_warehouse`, `iam.approval_request` |
| Item master | `master.item_master`, `master.item_uom`, `master.item_warehouse` |
| Configuration | `config.policy_definition`, `config.policy_version` |
| Operations | Inbound receiving and putaway, inventory balances and movements, outbound orders, wave planning and allocation, picking, packing, loading and shipping |
| Integrations | External messages, processing jobs, retries, and audit history |

V1 creates the `tenant` and `facility` schemas. V2 adds the `master`, `config`, and `audit` schemas and the first five business tables. V3 adds IAM and scoped role grants. V4 adds catalog revisions and audit storage. V5 separates migration and runtime privileges. V6–V10 add 15 master tables, domain permissions, and an item history index. Flyway keeps its own history in `warehouseos_meta`.

Keycloak issues OIDC access tokens. The browser uses PKCE and the Spring Security resource server validates issuer, audience, signature, and expiry using the configured issuer's keys. IAM resolves permissions from PostgreSQL for each request, so disabling a profile or revoking a grant affects existing bearer sessions. Logout ends the browser and refresh session. Access tokens are still checked against their expiry and current authorization.

Business audit snapshots share the catalog, IAM, or master data transaction. The backend runtime has append and read access to audit tables, and Flyway's schema owner has separate credentials. See the [identity and audit contract](identity-and-audit.md), [catalog API](enterprise-foundation.md), and [verification ledger](../DEVELOPMENT_STATUS.md).

Master Data uses a typed JDBC repository for scoped pagination, exact decimals, and revision-checked writes. Domain validation locks the item aggregate during changes to conversions, packaging, and warehouse rules. The database enforces tenant, item, company, and warehouse relationships. Warehouse readers see items through active assignments. Lifecycle changes retain record IDs, and the runtime role has no physical-delete grant in the master schema. See the [Master Data API and metadata](master-data.md).

Inbound, quality, foundational inventory, and putaway run in one modular Spring transaction boundary. Operational writes lock the warehouse anchor before validating stock, dock occupancy, tolerances, or destination capacity. Receiving pins a policy revision and uses a durable idempotency key. Putaway revalidates its reservation and posts a location move without changing physical on-hand. The application commits inventory history, business audit, and outbox events with the originating warehouse transition. See the [Inbound module contract](inbound.md).

Phase 7 centralizes physical stock writes in InventoryLedger. Inventory position projections derive availability from active assignments, location, holds, reservations, expiry and operating locks. Inventory movement and putaway share capacity checks. Count variances post corrections through the adjustment workflow with independent approval. The inventory transaction boundary includes audit and durable outbox records. See the [Inventory data dictionary and API](inventory.md).

Phase 8 adds scoped outbound demand with immutable conversion, destination and route snapshots. Conditional domain commands maintain order state, quantity disposition, audit and durable events together. Revisioned warehouse policies drive eligibility previews against the shared Inventory availability projection. See the [Outbound architecture and API](outbound.md).

Phase 9 shares a per-position supply budget across every line in a wave plan. Release takes the warehouse anchor and revalidates the selected plan before creating Inventory-owned reservations, outbound commitments and initial pick tasks in one transaction. An exact scoped database operation controls outbound counter changes. Lifecycle evidence, audit and outbox records carry the same correlation. See the [Wave planning and allocation contract](waves.md).

Phase 10 extends the work-task lifecycle with exclusive claims and replenishment dependencies. RF picks move committed stock into order-specific totes. Packing and staging then move the same stock while preserving the warehouse total. Domain functions reconcile protected counters to inventory and execution evidence in the same transaction. See the [Picking and packing contract](execution.md).

Phase 11 links staged cartons to shipments, load tasks, outbound dock appointments, trailer visits, closure evidence and internal documents. Both dock directions share the warehouse lock and occupancy rules. The shipping transaction reconciles physical ledger deductions, protected fulfillment counters, audit and outbox against accepted scans and the current closure. Gate departure records dispatch after the required confirmations and manifest. See the [Shipping operating contract](shipping.md).

Phase 12 adds a single-node scheduler backed by durable PostgreSQL work and attempt records. Registered handlers run with leases, scoped configuration, dependency and maintenance rules. Inbound service identities enter the existing business APIs through validated, versioned messages. Outbound subscriptions add delivery evidence to the existing outbox. Controlled local HTTP uses a stable event identifier and supports at-least-once delivery with receiver deduplication. See the [Console and Integrator contract](operations.md).

## Warehouse Copilot

Phase 13 implements a React Copilot sidebar, scoped Knowledge Center and explicit contextual analysis. Spring verifies Keycloak, the current tenant and warehouse grants, conversation ownership and each registry permission. The loopback FastAPI engine produces typed plans. A fixed local LangGraph extracts the intent, entity references and supported parameters. Spring executes at most one registered read with the signed operator identity and retains correlation, evidence and usage.

PostgreSQL stores chat and evidence in `ai` and versioned, access-controlled documents in `knowledge`. Release, adjustment, retry, replay and cancellation can produce review-only proposals. Changes continue through the existing human-operated workflows. The optional Gemini adapter checks fixed intent labels only, and real-provider acceptance is tracked separately in the capability ledger. See the [Copilot API and architecture contract](copilot.md).

## Database-aware incident resolution

Phase 15 adds a persisted support workflow. Spring leases one finite investigation step at a time and rechecks the current operator's grants before each registered read. PostgreSQL retains revisions, evidence references and review-only recommendations. Gemini receives bounded signal labels and temporary references and can provide qualified interpretations. The incident service uses the Workbench's independent query validation and scope enforcement. [Support architecture and API](support.md)

Phase 16 adds scoped recovery plans with immutable revisions, human approval, persistent attempts and exact step receipts. Spring revalidates current grants and business state, then invokes existing domain services in the receipt transaction. Post-execution evidence links to the original incident and its read-only verification. [Recovery architecture and API](recovery.md)

Phase 17 captures warehouse-local metrics and immutable feature snapshots through scoped projections. CPU-based forecasting, workload and anomaly algorithms run behind the existing loopback engine. Spring persists evaluations, conditional model decisions and recommendation evidence. Verified operational outcomes and synthetic evaluations retain separate provenance. [AI Intelligence architecture and API](intelligence.md)

Phase 18 adds a loopback automation simulator gateway for pick-to-light, carton routing, label requests and heartbeats. It stores durable delivery and event evidence and invokes existing picking services under a signed operator identity. Automation contributes read-only diagnostics and incident evidence to the Copilot and Support Engineer. [Automation protocols and API](automation.md)

Phase 14 introduces the SQL Workbench and Database Explorer. Gemini can propose restricted SQL and interpret a result-presence observation. The Python engine parses proposals with SQLGlot. Spring compiles a bounded typed plan and uses a separate PostgreSQL login to read approved projections after explicit user authorization. The security-barrier views verify a short-lived warehouse scope lease bound to the executing database connection. This design keeps diagnostic grants off operational base tables and avoids extending row-level policies across the existing operational schemas. Security-invoker views would require more underlying grants for this login. [SQL Workbench contract](workbench.md)

Maintain a versioned data dictionary of table relationships, operational statuses, and allowed diagnostic views. Scope diagnostic access to the operator's tenant and warehouse. Use a dedicated read-only identity with allowlisted queries or views, timeouts, row limits, sensitive column controls, and query auditing.

Phase 5 provides the first business metadata and deterministic quality rules for missing dimensions, invalid unit conversions, incomplete packaging, and missing warehouse configuration. The quality endpoint reads within the caller's scope and returns rule identifiers and concrete findings. Predictive diagnostics remain planned.

Phase 6 adds a scoped diagnostic read model for overdue ASNs, receipt exceptions, idle receipts, missing putaway work, failed location selection, quarantine, and missing confirmation evidence. The Inbound Planner reports the observed state and the matching rule.

Phase 7 adds scoped inventory integrity findings and read-only evidence for balances, commitments, counts, expiry, reconciliation and missing confirmations. Imported snapshots preserve raw rows, normalized base quantities and the ledger interval used in comparison. The support SQL and API return deterministic findings for later incident tooling. Corrections use the authorized adjustment workflow.

Phase 8 exposes warehouse-scoped demand, missing planner previews, inactive master configuration, import errors, and missing correlated confirmations. The planner and order details have stable URL parameters so future Copilot tools can direct an operator to evidence. See the [Outbound diagnostics contract](outbound.md#navigation-and-diagnostics).

Phase 9 adds scoped planning and release findings, including stale revisions, stock and candidate evidence, missing reservations or tasks, and counter or outbox inconsistencies. The wave planner and operational pages expose stable scope and wave filters for later incident navigation. See the [Wave diagnostics contract](waves.md#events-and-diagnostics).

Phase 10 adds scoped task, replenishment, pick, carton and staging diagnostics. Findings carry business references and correlation IDs to connect inventory moves, audit, confirmations and outbox events. See the [Execution diagnostics contract](execution.md#events-and-diagnostics).

Phase 11 adds bounded shipping diagnostics for staging, loading, closure, stock posting, commitment completion, fulfillment, outbox and dispatch. The workspace exposes stable scoped navigation with deterministic diagnostic codes. See the [Shipping diagnostics contract](shipping.md#events-and-diagnostics).

Phase 12 correlates operational alerts, scheduling outcomes, masked messages, delivery attempts and confirmed acknowledgements. The Console and Integrator expose stable scoped navigation and bounded diagnostics for future incident tools. See the [operational diagnostics SQL](operations-diagnostics.sql).

- **Stuck wave allocation** Correlate wave state, allocation progress and exceptions, inventory availability, job execution, and approved lock telemetry. Return the supporting observations, likely cause, and an authorized retry or escalation path.
- **Load failing to close or dispatch** Compare assigned and loaded cartons, scan confirmations, shipment state, and integration events. Identify the missing transition and link to the relevant work item or approved recovery action.
- **Inventory discrepancy** Compare balances with the transaction ledger and surface the evidence for a reconciliation workflow.

Record the evidence and recommended remediation on the incident. Apply production changes through the WMS APIs with authorization and the applicable approval.

## Delivery order

1. Establish backend health, a React starter, and the PostgreSQL migration path.
2. Build tenant and facility setup, then warehouse-scoped access and item master data.
3. Add inbound, inventory, outbound order management, waves and allocation, outbound execution, and operational audit.
4. Introduce Copilot and incident diagnostics after their business APIs and evidence sources exist. Phase in Kafka, Redis, AI infrastructure, and production deployment tooling as their workflows require them.
