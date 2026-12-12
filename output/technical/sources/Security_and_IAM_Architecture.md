# Security and IAM Architecture

## Authentication and scope
The public browser presents an authorization-code request with PKCE. Keycloak authenticates the user. Spring independently validates token issuer, audience, signature and expiry. WarehouseOS checks the active profile, effective permission and tenant and warehouse assignments. The restricted reviewer signs in to a synthetic warehouse.

## Network and credential controls
Caddy serves approved application and realm paths. Database ports, the internal AI endpoint and Keycloak administration remain loopback or private. Demo and development identities and data stores are isolated. Runtime credentials are injected through protected local or deployment configuration.

## Data and workflow controls
Migration and runtime identities have different database privileges. Workbench uses a separate read-only access path. Audit records preserve actor, scope, correlation and business reference. State machines, revisions and idempotency protect inventory and business operations. Recovery approvals and execution evidence remain separate.

## Verification and residual risk
Hosted checks exercise signed access, reviewer restrictions, unauthorized writes and warehouse boundaries. Gitleaks scans source history. Trivy enforces the repository HIGH and CRITICAL image policy. See docs/container-security.md and FINAL_RELEASE_REPORT.md for the actual blocked release status and package-level risks.

## Scope of published material
Only synthetic records and disposable reviewer access belong in the public demonstration. The documentation and archive exclude private runtime values, administrator credentials and database dumps. Public demo availability depends on the host laptop and tunnel.
