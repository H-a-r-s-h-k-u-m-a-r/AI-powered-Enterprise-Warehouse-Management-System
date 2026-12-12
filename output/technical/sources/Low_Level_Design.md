# Low-Level Design

## Request processing
Keycloak authenticates the browser using the public client and PKCE. Spring validates the JWT signature, issuer, audience and expiry. Application code resolves the profile and scope assignments. A controller accepts a typed payload, validates scope and permission, then calls the relevant domain service.

## Inventory and fulfillment
Catalog data supplies units and packaging. Domain services check revision and lifecycle constraints before mutation. Reservation references tie outbound demand to allocated stock. Picking and shipping share reservation-backed evidence. A shipment confirms only when its load, staging and execution checks are satisfied. Audit entries and eligible outbox records accompany the transaction.

## Transaction correctness
The database enforces scoped foreign keys and uniqueness. Service commands use optimistic revision checks or warehouse serialization where concurrent mutations could conflict. Idempotent operations preserve a stable result without duplicating stock, task or delivery mutations. Troubleshooting starts with the correlation ID and verified business reference.
@figure lifecycle | Command order and prerequisites across the lifecycle.

## Worker and integration behavior
The scheduler claims eligible work and records attempts. Integration request and delivery records preserve identity across controlled retries. Automation commands and acknowledgements carry scoped identifiers. Ambiguous physical outcomes require operator review. An acknowledgement alone cannot change fulfillment, shipping or printing success.

## Incident and recovery
Support findings link to stored evidence. A recovery request selects a registered command with prerequisites and policy evaluation. Approval, execution, attempt evidence and post-execution verification are recorded separately. A failed precondition rejects or stops execution.

## Implementation references
See docs/inventory.md, docs/waves.md, docs/execution.md, docs/shipping.md, docs/operations.md and docs/recovery.md for versioned command details.
