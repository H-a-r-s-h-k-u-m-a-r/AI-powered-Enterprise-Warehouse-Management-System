# Software Requirements Specification

## Users and boundaries
Platform administrators manage identities and initial access. Warehouse administrators manage assigned warehouses. Receiving, inventory, outbound and dispatch staff use separate operation grants. Console and integration operators inspect operational work. Support investigators and recovery approvers have separate grants. An external reviewer uses a synthetic warehouse with read-only scope.

## Functional requirements
FR-01. Authenticate using Keycloak. Resolve tenant, warehouse and effective permissions independently for each protected request.
FR-02. Maintain scoped warehouse configuration and reference data, including UOM conversions, packaging, location rules, customers and routes.
FR-03. Accept and reconcile inbound purchase orders and ASNs. Receive, inspect when required, and put away stock with traceable inventory records.
FR-04. Validate outbound demand, identify eligible inventory, plan a wave, release reservations and create tasks.
FR-05. Confirm physical execution through picking, packing, staging, loading, shipment confirmation and dispatch. Reject invalid order or inventory transitions.
FR-06. Persist scheduler and integration work, execution attempts and retry history. Keep irreversible or ambiguous outcomes visible to operators.
FR-07. Provide bounded Copilot and Workbench tools, evidence-backed investigations, approved recovery and advisory predictions. Preserve evidence and scope on every access.
FR-08. Expose controlled automation simulation and print acknowledgement with replay protection. Keep business confirmation separate from transport acknowledgement.

## Quality and operational requirements
QR-01. Run on Windows with Java 21 and 8 GB RAM. Keep development and synthetic demonstration stores separate.
QR-02. Use versioned Flyway migrations and tested backup and restore. Test upgrades against a seeded isolated database.
QR-03. Use HTTPS externally and enforce same-origin identity and routing. Prevent public access to administrative identity paths, database and internal AI endpoints.
QR-04. Scan source history and images. Reject HIGH or CRITICAL image findings under the current gate. Publish artifacts only after the gate and approval.
QR-05. Report actual checks, compatibility and availability limits. Evaluate resource usage with bounded synthetic measurements.

## Acceptance mapping
FR-01 through FR-08 map to the relevant source domains and authenticated regression. QR-01 through QR-05 map to docs/deployment.md, docs/production-operations.md, the hosted workflow and the final release report. Automated regression, external hosting verification and automatic Windows startup are separate gates.
