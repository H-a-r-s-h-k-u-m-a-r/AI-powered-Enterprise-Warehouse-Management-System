# SQL Workbench and Database Explorer

The workbench provides scoped PostgreSQL diagnostics in the existing React and Spring Boot applications. It uses Keycloak and persisted IAM grants, the existing loopback Python engine, the Gemini sandbox opt-in, and the diagnostic evidence shipped with the warehouse modules.

## Start locally

Run `.\database\local-postgres.ps1 -Action Start -TestDatabase` for verification. The helper provisions `warehouse_diagnostics` separately from `warehouse_app` and `warehouse_runtime` and passes its DPAPI-protected password to the Spring process as `WAREHOUSE_DIAGNOSTICS_PASSWORD`. Flyway V55 expects the role to exist. For an independent PostgreSQL environment, create the separate role before migration and configure the credential in Spring's process environment. The local implementation accepts the project loopback development and test database URLs.

Start the Python engine and Spring using the [Copilot setup](copilot.md#windows-configuration). Python needs the pinned packages in `ai-engine/requirements.lock`. Enable the warehouse model policy before asking Gemini to propose SQL. The engine and Spring share the existing separate internal bearer. Keep the Gemini key in the Python process.

Open **SQL Workbench** (`AI_SQL_WORKBENCH`, `/copilot/sql`) or **Database Explorer** (`DATABASE_EXPLORER`, `/copilot/sql/explorer`). The warehouse can be linked with `tenant` and `warehouse`. Copilot can link to those routes, look up registered projection metadata, and list approved diagnostic templates. The workbench handles proposal review and execution.

## Query workflow

1. Open a library template, load a saved query, write a bounded `SELECT`, or ask a warehouse question. Gemini receives a controlled vocabulary derived from the question and the selected approved relation. Free-text identifiers, typed parameter values, query results and unrestricted schema details stay local.
2. Review the proposed query and parameters. Submit **Validate SQL**. Python parses PostgreSQL with SQLGlot. Spring independently checks the returned typed query plan against the permission-filtered catalog. The workbench records an approval with the actor, warehouse, query and parameter fingerprint, catalog revision and ten-minute expiry.
3. Select **Execute read-only query**. Spring checks current permissions and the approval again, rebuilds SQL from approved identifiers and fixed operators, and binds values through JDBC. If the SQL, parameters, current grants or catalog revision change, validate again.
4. Review the evidence, row count, timing and correlation ID. The deterministic summary identifies the projection and scope and describes empty results as absence in that projection at execution time. A `COUNT(*)` query returns one row containing a calculated value. The grid displays that value separately from the number of result rows. If the provider policy permits, **Explain with Gemini** adds a separate interpretation and possible checks. The model receives approved relation metadata and a result-presence label. The observed row count and result values remain local. For CSV, use the authorized execution and export action. The grid and export both use bounded response rows.

The supported syntax is a single SELECT over one schema-qualified `diagnostics` projection, with explicitly named unquoted columns or `COUNT(*)`, up to four AND-connected comparisons against named parameters, up to two sort columns, and a maximum of 50 rows. Business relationships are available in the explorer. Registered projections incorporate approved joins where needed. Unsupported syntax includes ad-hoc joins, subqueries, aliases, CTEs, locks, casts, literal predicates, functions other than the explicit count, and write or session commands. Values are bound by the catalog type. Saved SQL retains placeholders and requires a fresh validation with values when reloaded.

SQLGlot parses the input into a PostgreSQL AST. A closed AST grammar walks the supported nodes and rejects the rest. Spring passes its own reconstruction to JDBC. For this local milestone, the SQL editor uses a browser text area with monospace text and standard keyboard controls. Monaco was evaluated and deferred to avoid adding the editor bundle and worker setup. [SQLGlot parser documentation](https://sqlglot.com/sqlglot.html) · [Monaco Editor](https://github.com/microsoft/monaco-editor)

## Scope and resource controls

- Keycloak authentication uses the existing signed bearer flow. `ai.sql.read` enables scope selection and metadata. Generation, execution and export also require `ai.sql.generate`, `ai.sql.execute` and `ai.sql.export` respectively. Each approved view requires its domain read permission.
- The execution role is an independent database login. It owns no business objects and receives SELECT on diagnostic projections. The migration revokes public temporary table creation in the project databases. A trusted Spring connection issues a short-lived scope lease. Approved security-barrier views verify its random token, the PostgreSQL backend PID, expiry and login. A different connection or a caller-controlled scope setting cannot match another backend's lease. Scope is applied inside each view, independent of any user predicate. PostgreSQL's built-in system metadata remains available according to its platform defaults to direct database clients. The workbench API and compiler only expose approved projections.
- Execution uses a read-only transaction and a controlled `pg_catalog` search path. At most two workbench executions run in this local Spring process. The read and preflight each have a 2.5-second statement timeout and a 200-millisecond lock timeout. A bounded internal `EXPLAIN (FORMAT JSON)` checks an estimated cost ceiling of 25,000 before execution. PostgreSQL estimates are workload-dependent. The compiled query caps rows at 50 and limits result payloads to about 60 KiB. Cancellation targets an active JDBC statement under the authenticated actor and scope.
- The audit history stores step, approval references, query fingerprint, prompt version, correlation, provider, outcome, duration and row count. An accepted proposal retains the allowlisted question tokens and compiled SQL. Validations retain the safe SQL shape and parameter types. The API retains no raw questions, query result rows or parameter values. History is visible to its owner for 30 days, and validation activity purges expired rows for the current warehouse. Saved queries remain owner-scoped.

## Catalog and library

V55 adds the approved projections, per-connection scope leases, validation, history and saved SQL. V56 publishes relationships, a business glossary, lifecycle definitions, source index flag evidence, selected master and knowledge projections and two Copilot metadata tools. V57 records proposal evidence and explicit result interpretations. V58 ties diagnostic evidence to the facility catalog through tenant, company and warehouse foreign keys. Validation and query execution can record evidence before operations are configured for the facility. The catalog derives type, relation, constraint columns and index flag evidence from PostgreSQL catalogs for approved sources. Source constraints describe underlying objects. View output may have its own nullability. Changes to the permission-filtered catalog or a view definition produce a new revision and invalidate earlier approvals. Catalog search uses PostgreSQL English full text over registered relation names and descriptions.

| Domain | Approved projections and evidence |
| --- | --- |
| Tenant, facilities, master | Location and zone IDs are scoped by the warehouse and owning company. Item assignments expose pick mode, base UOM and replenishment policy. |
| Inbound and putaway | Missing receipt against an overdue ASN, incomplete receiving and stock waiting for a putaway assignment use the deterministic inbound diagnostic facts. |
| Inventory | Positions separate physical on-hand, eligible units, reservations and holds. Integrity findings reuse the inventory diagnostic view. |
| Outbound | Order eligibility and commitment findings carry operational references and correlation IDs. |
| Wave, pick and pack | Wave plans, shortages, releases, picking, packing and staging use the established wave and execution projections. |
| Loading and shipping | Shipment progress separates staged, loaded and actually shipped quantities. Verification, closure and confirmation findings retain their existing domain definitions. |
| Console, Integrator, outbox | Execution status, message outcomes, delivery acknowledgement, host and backlog findings exclude source payloads and job arguments. |
| Knowledge | Active warehouse-visible publication metadata includes revision counters and codes. Document content follows Knowledge Center permissions. |
| Indexes | The diagnostic library exposes PostgreSQL readiness and validity flags for registered source indexes. These flags provide catalog evidence and cannot prove absence of corruption. |

Interpret quantities in their documented base units. Diagnose empty or stale findings against the source workflow and observation time. A known condition or relationship is evidence to investigate, with root cause subject to corroboration. See the [verification ledger](../DEVELOPMENT_STATUS.md) for the tests that ran.

### Template parameters and evidence

Every template selects the permitted columns of its registered projection and returns up to 25 matching rows. The named filter `:value` is prefilled where shown. Use the generated SQL and the explorer's column dictionary to interpret each returned row.

| Template | Preset `:value` | Evidence and interpretation |
| --- | --- | --- |
| `MISSING_ASN` | `MISSING_ASN_RECEIPT` | An overdue ASN has no linked receipt line. Check the appointment and receiving references. |
| `INCOMPLETE_RECEIVING` | `STUCK_RECEIVING` | Open or partial receiving with overdue activity. Check the receipt and last observation time. |
| `PUTAWAY_BACKLOG` | `MISSING_PUTAWAY_TASK` | Received stock lacks an active putaway assignment. Review the original receiving and location state. |
| `INVENTORY_DISCREPANCY` | `INVENTORY_RECONCILIATION_DISCREPANCY` | An unresolved reconciliation difference. Confirm the affected position and corresponding inventory history. |
| `RESERVATION_INCONSISTENCY` | `ORPHANED_RESERVATION` | A reservation has no valid demand link under the source diagnostic. Check its lifecycle and demand references. |
| `ORDER_ELIGIBILITY` | No parameter | Outbound validation and eligibility findings. Use the code and observation time to identify the condition. |
| `WAVE_SHORTAGE` | `ALLOCATION_SHORTAGE` | A recorded allocation shortage for a wave. Availability can change after evaluation. |
| `MISSING_PICK_TASK` | `MISSING_PICK_TASK` | Allocation evidence without corresponding pick work. Verify the release and allocation references. |
| `REPLENISHMENT_DEPENDENCY` | `UNFULFILLED_REPLENISHMENT` | Pick work associated with an unfulfilled replenishment dependency. Verify the current work status. |
| `PICKING_EXCEPTION` | No parameter | Execution findings include picking discrepancies. Read the code to distinguish these from packing and staging conditions. |
| `CARTON_CLOSURE` | `CARTON_CLOSURE_FAILURE` | Carton closure consistency findings. Follow the carton reference into execution. |
| `INCOMPLETE_LOAD_VERIFICATION` | No parameter | Shipping findings include incomplete loading and verification errors. Read the finding code with its load reference. |
| `SHIPMENT_CONFIRMATION` | No parameter | Shipping findings include missing confirmation and deduction inconsistencies. Compare the shipment and inventory references. |
| `UNDELIVERED_SHIPMENT` | `SHIPMENT_NOT_EXTERNALLY_DELIVERED` | A confirmed shipment has a pending subscribed delivery. Inspect the outbox attempt and acknowledgement state. |
| `FAILED_MESSAGE` | `DEAD_LETTER` | Integrator inbound messages in dead-letter status. Review the interface and correlation ID. |
| `JOB_NOT_STARTED` | `QUEUED` | Job executions currently queued. Use their creation and schedule timestamps to evaluate age. |
| `FAILED_JOB` | `FAILED` | Job executions whose outcome is failed. Follow execution logs for the cause. |
| `STALE_HOST` | `MISSING_HOST_HEARTBEAT` | Host heartbeat exceeded its configured interval. Check current host and worker evidence. |
| `OUTBOX_BACKLOG` | `OUTBOX_BACKLOG` | Subscribed delivery work beyond its threshold. Check retries and receiver acknowledgement separately. |
| `INDEX_VALIDITY` | No parameter | PostgreSQL catalog flags for registered indexes. A valid flag cannot establish absence of corruption. |

### Live acceptance

After starting the isolated test database, Keycloak and the authenticated Python engine with the securely configured sandbox credential, set `WAREHOUSE_TEST_WORKBENCH_GEMINI_MODEL` to the configured model identifier. Run `.\mvnw.cmd '-Dtest=ConsoleAcceptanceTest#isolatesTheWorkbenchAndExecutesOnlyValidatedReads' verify` in `backend` with the existing signed test variables. The test validates and executes generated SQL for six synthetic workflows and compares each count to the known fixture. It also verifies a model explanation of an authorized job result. Provider timeouts, malformed responses and unapproved SQL leave the proposal unapproved. [Secure local credential setup](copilot.md#windows-configuration)

## API

Warehouse scope uses `/api/v1/copilot/tenants/{tenant}/warehouses/{warehouse}/sql`.

| Method and path | Result |
| --- | --- |
| `GET /catalog?q=…` | Revision, searchable approved relations and columns, source constraints and indexes, relationships, statuses and glossary |
| `GET /templates` | Bounded SQL and preset filters for approved diagnostics |
| `GET /saved`, `POST /saved` | List own saved queries or save validated SQL with a name |
| `POST /propose` | Propose a query with its approved relation, expected columns, row limit, parameter types, interpretation and assumptions, or return a clarification |
| `POST /validate` | Approve a structured SELECT and parameter map for this actor, scope and revision |
| `POST /execute` | Run a bound read or export, with validation and execution IDs |
| `POST /executions/{id}/cancel` | Request cancellation under the same actor and scope |
| `GET /history`, `POST /feedback` | Inspect recent steps and record validation feedback |
| `POST /history/{id}/explain` | Explain an owned, successful execution in the current authorized schema revision |
