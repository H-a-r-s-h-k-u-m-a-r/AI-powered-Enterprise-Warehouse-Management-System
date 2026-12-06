# Enterprise Master Data

Master data belongs to a tenant. Warehouse assignments and storage rules also belong to a company warehouse within that tenant. A scoped relationship uses composite foreign keys to reject tenant, item, or warehouse mismatches. [PostgreSQL constraint reference](https://www.postgresql.org/docs/18/ddl-constraints.html)

The Spring Boot master-data module uses typed field definitions, JDBC persistence, domain validation, transactional application services, and the existing Keycloak and audit services. The registry restricts SQL identifiers to known tables and fields. Request values are bound parameters. Item-level writes lock the parent while validating related records. Row versions protect updates from stale clients. The runtime role has no DELETE privilege on the master tables.

## API conventions

Routes begin with /api/v1/master/tenants/{tenantId}. The tenant picker reads /api/v1/master/tenants. Item and category collections use /items and /categories. Under /items/{itemId}, item attribute collections use /uoms, /packaging, /dimensions and /barcodes. Warehouse item collections use /items/{itemId}/warehouses/{warehouseId}/assignments and /storage-rules.

List responses contain items, page, size, and totalElements. Use page (zero-based), size (1–100), q (case-insensitive substring over searchable fields), status (ACTIVE or INACTIVE), sort, and direction (asc or desc). Sort accepts id, status, updated_at, or a searchable field. Sorting always has an ID tie-breaker.

POST creates a resource from a status and attributes object. A record includes its ID, parent IDs, version, status, attributes, and timestamps. IDs and versions are serialized as decimal strings. Exact decimal inputs and outputs also use strings. GET and successful writes return an ETag. PUT replaces the supplied fields. PUT and DELETE require the quoted ETag in If-Match. DELETE deactivates a record and preserves its identity and links. PUT can reactivate a record once the same business constraints pass. Conflicts return 409, stale writes return 412, and a missing write revision returns 428. Field errors use the existing problem details body with an errors map.

ACTIVE enables use by the relevant business workflow. INACTIVE preserves the record for history and existing relationships. Inactive codes remain reserved. Reclassification and deactivation rules prevent active dependencies on categories, packaging units, assignments, and other referenced master records.

## Item business metadata

| Table | Attributes and relationships |
| --- | --- |
| item_category | Tenant code, display name, and optional description. Active items can use an active same-tenant category. |
| item_master | SKU in code, name, optional description, external ID, category, and base unit. Lot and serial flags govern traceability. Expiration requires lot control and a positive shelf life in days. Hazmat, temperature-control, and conveyable flags describe handling. |
| item_uom | Alternate unit code, name, and exact baseFactor. The item's base unit has an implicit factor of one. Additional factors must be positive. A packaging reference protects the conversion code and factor. |
| item_packaging | EACH, INNER, CASE, or PALLET. EACH uses the base unit. Larger tiers link to a same-item unit whose factor is an integer greater than one. Larger active tiers must contain whole multiples of smaller active tiers. |
| item_dimension | Length, width, and height in millimetres and weight in grams for a packaging tier. Values are positive exact decimals. |
| item_barcode | UPC, EAN, or OTHER and the scanner value. UPC and EAN require valid check digits and share a normalized GTIN namespace. OTHER identifiers are compared case-insensitively. Identifiers are reserved across an entire tenant. |
| item_warehouse | One assignment per item and warehouse. Pick mode, optional default zone, replenishment flag, optional quantity bounds in base units, and handling instructions. |
| item_storage_rule | Warehouse assignment, code, name, optional zone, handling classification, optional Celsius bounds and stack limit, and hazardous-material allowance. Cold handling requires both temperature bounds. |

For EACH packaging, the editor displays the item's base unit and saves a null `uomId`, the established implicit factor of one. Choose an existing item conversion for INNER, CASE or PALLET. The list shows the scoped unit code and name. For example, an EA base with CS = 20 EA and PLT = 500 EA uses two alternate units. [UAT backlog](uat-backlog.md)

The common columns id, tenant_id, status, version, created_at and updated_at identify and version each row. An item child also has item_id. Warehouse children include warehouse_id and company_id for the ownership chain.

Tenant administrators maintain global item records and onboard items to warehouses. Warehouse managers maintain warehouse settings for existing assignments. Warehouse readers use warehouseContext on item and item-detail reads. The item projection includes active assignments for that warehouse. Other tenant-wide lists require tenant-wide access. IAM grant changes and account disablement take effect on the next API request.

## Trading-partner and reason-code metadata

| Table | Attributes and relationships |
| --- | --- |
| address_master | Address code, display name, street lines, city, region, postal code, and ISO 3166-1 alpha-2 country code. |
| supplier_master | Supplier code and name, optional address, contact name, email, and phone. |
| customer_master | Customer code and name with the same contact and address fields. Active stores require an active customer. |
| store_master | Store code, name, optional independent address and contact, and a customer in the same tenant. |
| carrier_master | Carrier code, name, optional address and contact. Active routes using a carrier block its deactivation. |
| route_master | Route code and name, distinct origin and destination addresses, and an optional carrier. Active routes need active references. |
| reason_code | Code and name with optional description, transaction type, and comment requirement. Codes are unique per tenant and transaction type. |

Tenant-scoped paths are /suppliers, /customers, /stores, /carriers, /addresses, /routes, and /reason-codes. Each uses the same list, create, read, update, and deactivate contract. See all request fields in the [OpenAPI specification](master-data.openapi.yaml). [OpenAPI 3.1 reference](https://spec.openapis.org/oas/v3.1.html)

## Authorization and history

| Permission pair | Scope and use |
| --- | --- |
| master.item.read and master.item.write | Tenant-wide item and category administration. Warehouse-scoped read grants expose only assigned items and their product attributes. |
| master.warehouse.read and master.warehouse.write | Read or maintain settings in a permitted warehouse. Initial assignment requires tenant-wide write authority. |
| master.partner.read and master.partner.write | Tenant-wide address, trading partner, and route administration. |
| master.reason.read and master.reason.write | Tenant-wide reason-code administration. |

Item and item-child events use the mutation transaction, actor, and correlation ID. GET /api/v1/audit/events accepts tenantId and masterItemId to include the item and related records. Add warehouseId for warehouse-only audit access. History is subject to the existing audit.read grant.

## Deterministic data quality

GET /items/{id}/quality uses the same read scope as the item record and optionally accepts warehouseContext. It returns method DETERMINISTIC and a list of concrete findings.

| Finding | Rule |
| --- | --- |
| MISSING_DIMENSIONS | EACH or another active packaging tier lacks active dimensions in millimetres and grams. |
| INVALID_UOM_CONVERSION | A stored alternate unit repeats the base code, has an invalid factor, or packaging uses an unavailable unit. |
| INCOMPLETE_PACKAGING | EACH is absent or a configured larger tier has an invalid conversion relationship. |
| MISSING_WAREHOUSE_CONFIGURATION | No active assignment exists in the tenant-wide view, or in the requested warehouse context when applicable. |

Results come from current records and fixed rules. AI predictions, recommendation generation, and operational route scheduling are future capabilities.
