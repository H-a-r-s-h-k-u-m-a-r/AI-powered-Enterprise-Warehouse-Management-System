# Enterprise Foundation

## Database

| Table | Parent | Code uniqueness |
| --- | --- | --- |
| `tenant.tenant_master` | Root | Global |
| `tenant.company_master` | Tenant | Within the tenant |
| `facility.warehouse_master` | Company | Within the company |
| `facility.warehouse_zone` | Warehouse | Within the warehouse |
| `facility.location_master` | Zone within the warehouse | Within the warehouse |

PostgreSQL generates IDs and enforces required names, code format, foreign keys, and uniqueness. A composite foreign key prevents assigning a location to a zone in another warehouse. Parent deletion fails while children exist. V2 also creates the `master`, `config`, and `audit` namespaces for their upcoming modules. Flyway adds the tables and Hibernate validates their mapping on startup.

## API

All collection routes support `GET` and `POST`. Append `/{id}` for item `GET`, `PUT`, and `DELETE`.

| Collection | Path |
| --- | --- |
| Tenants | `/api/v1/tenants` |
| Companies | `/api/v1/tenants/{tenantId}/companies` |
| Warehouses | `/api/v1/companies/{companyId}/warehouses` |
| Zones | `/api/v1/warehouses/{warehouseId}/zones` |
| Locations | `/api/v1/warehouses/{warehouseId}/zones/{zoneId}/locations` |

Write JSON has `code` and `name` fields. A code starts with an uppercase ASCII letter or digit and contains up to 32 letters, digits, underscores, or hyphens. A name has up to 120 characters and is trimmed when saved. Responses serialize IDs as strings to preserve the PostgreSQL `bigint` precision in browsers. Creation returns HTTP `201` with a `Location` header. Deletion returns HTTP `204`.

Lists accept zero-based `page` and `size` from 1 to 100. The defaults are 0 and 20. Results are ordered by code and ID and return `items`, `page`, `size`, `totalElements`, and `totalPages`. Validation failures return HTTP `400` with field errors in a problem response when available. Unavailable records or incorrect parent scopes return `404`. Duplicate codes and protected deletes return `409`.

The local profile serves administration on loopback and requires a Keycloak bearer access token. The backend filters lists and validates the applicable tenant and warehouse grant before serving catalog data or changes. Root catalog creation and deletion require global write access.

Item reads, creates, and updates return a string revision and an `ETag`. Send that revision using `If-Match` on `PUT`. A missing precondition returns `428`. A stale revision returns `412`. Successful writes add before/after audit snapshots in the same transaction.

See [Identity, Warehouse Access, and Audit](identity-and-audit.md) for identity setup, permission scopes, audit endpoints, and verification.
