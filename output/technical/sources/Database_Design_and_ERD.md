# Database Design and ERD

## Catalog source
Diagrams use PostgreSQL V79 catalog metadata collected with a read-only transaction. The inspected catalog returned 302 visible base tables, 5,182 constraints and 860 indexes, including partition-level metadata and migration history. In the ER diagrams each directed line points from the foreign-key table toward its referenced table. The companion schema-evidence file names selected constraints and indexes.

## Tenant, master data and IAM
Warehouse, zone and location are warehouse-operational scope. Tenant and company provide the organizational scope. Item master, item packaging and item UOM preserve catalog references. Application users, role grants, warehouse assignments and tenant assignments represent authorization separately from the identity provider. Audit history lives in the audit schema.
@figure erd-scope | Selected organizational, location, item and IAM relationships.

## Inbound and inventory
Purchase order and ASN headers carry the supplier-side process. Their lines preserve the scoped expected item and unit quantities. Inventory maintains balance, LPN, lot and serial records as applicable. Inventory transactions provide the stock ledger. Reservations and demand references protect consumption. Location and scope keys prevent stocking in the wrong warehouse.
@figure erd-stock | Purchase, physical stock, reservation and outbound demand entities.

## Wave and fulfillment
Outbound line demand progresses through planning and release. Wave allocation references bounded stock. Tasks, cartons and shipments reflect processing and confirmation. The fulfillment diagram shows only catalog-declared references among selected entities. Supporting relationships may go through bridge and line tables.
@figure erd-fulfillment | Selected outbound, inventory and execution entities.

## Evidence and history
Outbox events and delivery attempts preserve business publication evidence. Scheduler execution and attempt records retain worker history. The IAM and audit schemas protect sensitive administration. Support investigation and evidence records support recovery requests, approvals, attempts and verification. These domains preserve the warehouse and tenant boundary.
@figure erd-evidence | Selected audit, integration, investigation and recovery relationships.

## Physical design
Business-key uniqueness and scoped composite foreign keys preserve referential integrity. Quantity columns retain precision through UOM conversion. The scheduler queue has a priority/availability index. The metadata sheet shows index definitions as observed and contains no row data.
