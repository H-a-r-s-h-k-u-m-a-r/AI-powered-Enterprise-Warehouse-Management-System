# Final Project Report

## 01. Project title and attribution
WarehouseOS — AI-powered Enterprise Warehouse Management System. Prepared by Harsh Kumar for hackathon evaluation.

## 02. Abstract
WarehouseOS joins physical warehouse execution to traceable application evidence. A signed browser session drives orders, stock, wave allocation and fulfillment. Support tooling can explain what blocked a workflow and submit eligible recovery for approval.

## 03. Problem statement
When a shipment stalls, the responsible state can be a missing location assignment, unavailable stock, an unconfirmed task, a rejected integration event or a missing authorization. Operators need to inspect these dependencies and preserve custody of goods.

## 04. Project objectives
Build an executable receiving-to-dispatch workflow. Preserve stock and application scope through every change. Give users clear validation and operators traceable evidence. Run a zero-cost, synthetic public demonstration.

## 05. Scope
The implementation covers organizational setup, identity, master data, inbound, inventory, fulfillment, console operations, integration, applied AI and automation simulation. Production performance, hardware certification and customer adoption remain outside the verified evidence.

## 06. Existing approaches
Separate ERP, warehouse, automation and incident screens can provide valuable local context. WarehouseOS implements common business identity and audit links so an operator can follow a dependency from inventory through fulfillment and support.

## 07. Proposed solution
A modular transaction backend exposes browser work areas and scope-aware diagnostic APIs. Typed AI services help the operator navigate and read bounded evidence. Domain services control mutations through explicit policies and state checks.

## 08. Delivery method
Development acceptance tracks 24 capability groups. Each milestone records test commands, outcomes, schema impact and blockers. V79 is the current verified schema and 23 capability groups are currently verified.

## 09. System architecture
@figure system | WarehouseOS logical services and environment boundaries.
The public path is browser, HTTPS tunnel and Caddy. The reverse proxy serves React and routes approved application and realm paths. The backend runs local business transactions and calls the internal AI service. Demo and original development data are stored separately.

## 10. Technology stack
React and TypeScript, Java 21 Spring Boot, PostgreSQL and Flyway, Keycloak OIDC, FastAPI and Python, Caddy, ngrok, Maven, npm, Playwright and GitHub Actions.

## 11. Functional requirements
Manage tenant and warehouse scope. Complete PO and ASN intake, receiving, putaway, reservation, wave release, picking, packing, staging, loading and dispatch. Expose job and integration status, AI diagnostics, recovery approval and simulator controls. Enforce profile, permission and scope.

## 12. Quality requirements
Keep business state consistent under conflicts, duplicate requests and retry. Execute migrations and backups under separate controls. Preserve credential confidentiality. Verify the free Windows demonstration on an 8 GB host.

## 13. Organization and master data
Tenant, company, warehouse, zone and location provide scope. Items use quantity and packaging reference data. Suppliers, customers, stores, carriers and routes define participating entities. The UI displays the implicit base unit in packaging without creating a duplicate conversion.
@figure items | Actual synthetic item catalog.

## 14. Inbound receiving and putaway
The inlet workflow links a purchase order to a shipment notice. An eligible receipt records expected and actual quantities. Appointment and quality flows follow configured prerequisites. Putaway confirms placement to an eligible location.
@figure receiving | The actual receiving screen in the synthetic workflow.

## 15. Inventory and reconciliation
Stock has a warehouse, location, item and status. Lot, serial and LPN apply where configured. Reservations protect available quantities and preserve demand references. Inventory mutations record a ledger entry. Reconciliation checks observed balances against expected movement.
@figure inventory | Scoped inventory in the synthetic warehouse.

## 16. Outbound and wave release
Outbound order eligibility checks item, stock, holds and operational constraints. Wave planning evaluates a shared supply budget. Release makes allocation and reservation commitments transactionally and creates execution work.
@figure wave-planner | The actual Wave Planner.

## 17. Picking, packing and dispatch
The operator confirms assigned work within inventory constraints. Packing and staging build identifiable handling units. Loading and shipment confirmation follow readiness checks. The completed shipment provides a stable reference for inspection.
@figure lifecycle | Lifecycle and traceability.
@figure shipment-planned | Planned synthetic shipment before any shipment confirmation.
@figure shipment-confirmed | Confirmed shipment from an accepted synthetic workflow.

## 18. Console, Integrator and automation
Persistent job and delivery attempts provide evidence when operations fail. Integration preserves outbox identity across delivery. Simulator commands and acknowledgements exercise warehouse-facing automation behavior with bounded replay and separate business confirmation.
@figure operations | The scheduler, Integrator and Automation Simulator have separate execution evidence.
@figure jobs | Console execution history.
@figure automation | WarehouseOS Automation Console.

## 19. Database architecture
PostgreSQL schemas correspond to domain ownership. Composite keys preserve scope. The V79 catalog supplies actual ERD relationships, indexes and constraints. The design appendix and catalog report include additional entity groups.
@figure erd-stock | Catalog-backed inbound and inventory subset.
@figure erd-fulfillment | Catalog-backed outbound and execution subset.

## 20. APIs and implementation design
The React app uses typed HTTP clients to call scoped Spring API families. DTO validation, revisions, audit and outbox records are part of business commands. Flyway controls schema updates. The API appendix links controller and OpenAPI references.

## 21. AI architecture
Copilot uses typed intent and registered tools. Workbench applies scoped read-only controls. Support gathers evidence. Recovery requires applicable approval and current preconditions. Intelligence provides bounded advisory results. The optional Gemini provider is disabled in the public demonstration.
@figure ai | Authenticated AI requests, controlled tool calls and recovery.
@figure workbench-result | Executed bounded SQL against the authorized shipment projection.
@figure support-evidence | Evidence preserved in a synthetic incident.
@figure intelligence-forecast | Synthetic predictive evidence and the first forecast row.

## 22. Security and identity management
Keycloak handles the browser's code flow with PKCE. JWT claims and IAM grants control application access. Reviewer privileges are read-only and isolated. Internal AI APIs, identity administration and database ports are private. The published security review explains the blocked image gate.

## 23. Testing and performance evaluation
The recorded hosted regression passes 101 Java, 133 Python and nine authenticated Edge tests. Five image builds and Compose smoke passed on the rerun. That run reported six HIGH image findings, down from 11. The current delivery status and linked rerun are recorded in FINAL_RELEASE_REPORT.md. Bounded synthetic benchmarks preserve inventory and measure latency, contention and resource use.

## 24. Deployment and CI/CD
The stable free ngrok hostname fronts the Windows demo while its laptop is awake and connected. GitHub Actions builds and verifies the Linux deployment variants. Registry delivery requires strict vulnerability checks and approval.
@figure delivery | Separate verification and delivery stages.

## 25. Application screenshots
The warehouse overview shows counts from scoped APIs. The training material retains the source screenshots with their operational procedures and evidence limits.
@figure overview | WarehouseOS warehouse overview.
@figure copilot | Copilot's scoped navigation.

## 26. Business value and innovation
A shared reference from physical warehouse operations to evidence and review workflows helps an operator locate blocked transitions. Read-only external evaluation and isolated training provide repeatable demonstrations without operational data disclosure.

## 27. Known limitations
The public laptop host has no independent availability guarantee. Predictions use synthetic evidence. Hardware automation runs in simulator mode. Security image publication and OS logon verification depend on their documented acceptance results.

## 28. Future enhancements
After deployment acceptance, evaluate representative warehouse data, approved hardware specifications and independent host reliability. Measure operational value in field trials. Prioritize the accepted UAT backlog with actual usage evidence.

## 29. Conclusion
WarehouseOS demonstrates working warehouse execution and controlled AI assistance with reproducible synthetic examples. The verified capability ledger and release report give the exact accepted scope and unfinished checks.

## 30. References
[WarehouseOS source and project documentation](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System) and [public demonstration](https://cilantro-apple-cardinal.ngrok-free.dev). See the submission index for operational manuals, ERDs and engineering references.
