# Project Abstract

## Purpose
WarehouseOS is an enterprise warehouse management system for running and investigating a warehouse workflow from purchasing through dispatch. It connects inventory custody, fulfillment, identity and operational evidence so an operator can trace a failure back to the responsible business record.

## Implementation
A React and TypeScript client uses a Spring Boot modular monolith and a PostgreSQL database. Keycloak provides OpenID Connect sign-in. The backend validates tokens and scoped application permissions. A loopback FastAPI service supplies typed, bounded AI operations. WarehouseOS also includes a task console, an integration outbox and simulators for automation devices.
@figure system | WarehouseOS service boundaries.

## Demonstration
An isolated synthetic warehouse demonstrates receipt, putaway, reservation, picking, packing, staging, loading and shipment confirmation. The public reviewer explores a read-only projection. A training operator demonstrates mutations in a separate environment. Gemini is optional and disabled in the public demo.

## Evidence and scope
The current recorded hosted regression includes 101 Java, 133 Python and nine authenticated Edge tests. V79 is the verified database schema. Release coverage is 23 of 24 capabilities. The release gate and actual Windows sign-in check have separate evidence in FINAL_RELEASE_REPORT.md.

## Attribution
Prepared by Harsh Kumar for hackathon evaluation. See the [public repository](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System).
