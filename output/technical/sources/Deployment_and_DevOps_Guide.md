# Deployment and DevOps Guide

## Deployment variants
The free Windows reviewer demo uses an isolated PostgreSQL cluster, Keycloak, a Spring JAR, local FastAPI, a static React bundle, Caddy and an assigned ngrok HTTPS hostname. The production-oriented Linux Compose stack uses pinned images and a one-shot migration service. Image promotion requires the hosted security gate and approved delivery.
@figure delivery | Hosted evidence and the host-based demonstration path.

## Windows operation
In the canonical checkout run .\infrastructure\deployment\start-public-demo.ps1. Check service ownership and readiness with .\infrastructure\deployment\get-public-demo-status.ps1 and read the assigned URL with .\infrastructure\deployment\get-public-demo-url.ps1. Use .\infrastructure\deployment\stop-public-demo.ps1 to stop only the owned demonstration services.

## Release procedure
For Compose, supply the private environment and pinned manifest. Back up and verify restore before upgrades. Run the one-shot migration with the migration identity. Check the expected version before starting application runtime. Verify public HTTPS, issuer discovery, sign-in and reviewer authorization. Keep database, identity administration and internal AI routes private.

## Recovery and availability
A rollback needs a compatible application and database. Check the schema before selecting an earlier artifact. Restore only to an isolated database when verifying backup integrity. The permanent hostname remains assigned even when the laptop is unavailable. The host must remain awake, powered and networked to serve requests.

## References
[Public demo](https://cilantro-apple-cardinal.ngrok-free.dev) and [repository deployment guide](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/blob/main/docs/deployment.md).
