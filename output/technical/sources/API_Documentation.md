# API Documentation

## API conventions
The following are API families validated against the Spring controller mappings. Replace path placeholders with the caller's authorized scope. The API expects a Keycloak access token for protected requests. Obtain current identity and warehouse grants from GET /api/v1/me. The UI keeps tenant and warehouse identifiers in its own scope context.

## Catalog and administration
Master data routes are rooted at /api/v1/master/tenants/{tenantId}. The corresponding OpenAPI document, docs/master-data.openapi.yaml, specifies item, supplier, routes, UOM and packaging operations. IAM routes are rooted at /api/v1/iam. Audit routes are rooted at /api/v1/audit. Versioned policy endpoints live under /api/v1/administration/tenants/{tenant}/warehouses/{warehouse}/policies.

## Business command examples
The following three command families append /tenants/{tenant}/warehouses/{warehouse} to their /api/v1 prefix. Keep the warehouse unchanged across related commands and use the current revision and request identifiers where the operation contract requires them.
Inbound. Under /api/v1/inbound, POST /purchase-orders accepts demand, and POST /receipts creates a receiving session. POST /receipts/{id}/scan records a handling unit or product and POST /receipts/{id}/complete applies the completion checks. POST /putaway-tasks/{id}/confirm confirms a valid target and quantity.
Waves. Under /api/v1/waves, POST /waves/{id}/release commits the planned allocations and execution work. Authorization, scope, revision, order state and inventory constraints are checked at release.
Shipping. Under /api/v1/shipping, POST /shipments/{id}/confirm applies fulfillment and inventory effects using the current verified load context. POST /loads/{id}/dispatch records departure subject to its own checks.

## Operations and diagnostics
Console and integration operations use /api/v1/console/tenants/{tenant}/warehouses/{warehouse} and /api/v1/integration/tenants/{tenant}/warehouses/{warehouse}. Automation uses the same scoped suffix under /api/v1/automation. Consult docs/operations.md and docs/automation.md for command inputs and idempotency rules.

## AI APIs
Copilot requests use /api/v1/copilot/tenants/{tenant}/warehouses/{warehouse}. The SQL Workbench adds /sql under that scope. Support, Recovery and Intelligence use matching scoped roots under /api/v1/support, /api/v1/recovery and /api/v1/prediction. Internal FastAPI routes require separate service authentication and remain loopback.

## Client behavior
Treat 401 as an invalid or absent authenticated session. Treat 403 as a denied grant or scope. Preserve the correlation ID in a support case. Refresh the current record and revision after a stale or conflicting mutation. Retry idempotent operations only using their documented request key and state.

## Detailed operation contracts
Use the linked controller and domain contracts for request and response details. [Master data OpenAPI](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/blob/main/docs/master-data.openapi.yaml), [Inbound](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/blob/main/docs/inbound.md), [Inventory](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/blob/main/docs/inventory.md), [Wave planning](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/blob/main/docs/waves.md), [Shipping](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/blob/main/docs/shipping.md), [Workbench](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/blob/main/docs/workbench.md) and [Recovery](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/blob/main/docs/recovery.md).
