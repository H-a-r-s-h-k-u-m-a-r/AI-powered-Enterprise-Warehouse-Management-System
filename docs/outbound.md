# Enterprise Outbound Order Management

Outbound owns demand from intake through eligibility preview. It runs in the existing Spring Boot modular monolith and shares PostgreSQL, the warehouse operating lock, Keycloak, master data, audit, and the transactional outbox. Inventory supplies eligible stock facts from its scoped position projection. Intake, validation, cancellation, splitting, and eligibility never execute a stock mutation.

## Setup and permissions

Choose **Outbound** and select an authorized warehouse. Maintain item warehouse assignments, UOMs, destination addresses, customers, stores, suppliers and routes in Master Data. Enable the operation permissions the user needs in that warehouse, and add `outbound.read` for the operational workspace and lookups. Import and diagnostics each have separate read access to their own records.

Order types are store replenishment, e-commerce, customer, wholesale, transfer demand, vendor return and special. Store orders need an active store and its customer. E-commerce, customer and wholesale orders need a customer. Vendor returns need a supplier. Orders need an authorized active address or, for a transfer, a different warehouse in the same tenant and outbound read access there. A selected route must end at the delivery address. A delivery appointment also requires a delivery date. Source systems are RMS, OMS and ERP. They may submit through the external contract using an authorized identity.

## Data dictionary

| Table | Meaning and important columns |
| --- | --- |
| `outbound.outbound_order` | Scoped `code`, source system and external reference, source fingerprint, active master relationships, order type, priority, service level, requested and late ship dates, delivery date and instructions, seasonal event, lifecycle status, version, actor and correlation. |
| `outbound.outbound_order_line` | Immutable accepted demand. `line_reference` is unique per order. `requested_quantity`, `requested_uom`, `ordered_quantity` and `conversion_factor` preserve the accepted base quantity. Item and conversion versions are reported separately. Optional `lot_code` and `min_shelf_life_days` restrict supply. |
| `outbound.order_type`, `order_priority`, `order_service_level` | Controlled operational vocabulary. Lower priority rank means higher priority. Warehouse policy determines which ranks enter planning. |
| `outbound.order_address`, `order_route` | Immutable destination and route snapshots by order revision, linked to the original master row and master revision. Accepted address values stay fixed until a deliberate amendment. |
| `outbound.order_status_history` | Header and line transitions with previous/current status, reason, notes, actor, timestamp and correlation. Holds and amendments also record history. |
| `outbound.order_hold`, `order_exception` | Administrative holds and blocking or warning exceptions. The release and resolution actor, note and time are retained. |
| `outbound.order_split`, `order_backorder`, `order_cancellation` | Demand disposition with source/child line linkage and base units. Backorders hold a quantity until review, reopening, or full-line cancellation. |
| `outbound.order_fulfillment` | One row per accepted line. Initial counters are zero. Outbound domain commands own cancellation and split counters. Phase 9 applies the `allocated_quantity` delta through a scoped database operation. Picking, packing and shipping counters belong to later execution. |
| `outbound.order_release_request` | Order commitment contract. Phase 9 records each committed wave order and retires the request during approved cancellation. |
| `outbound.order_eligibility_result` | Immutable preview including order version, policy revision, warehouse-local day, output reasons, per-line coverage, actor, correlation, and evaluation time. |
| `outbound.order_import_batch`, `order_import_record`, `order_import_error` | Source, unique control reference, format, staged order sequence, verbatim JSON, status, linked accepted order and immutable error evidence per attempt. |
| `config.outbound_policy`, `config.outbound_policy_effective` | Immutable per-warehouse policy revisions and a projection of the current revision. |
| `outbound.diagnostic_finding` | Deterministic scoped facts with diagnostic code, reference, record IDs, observed time, policy revision, correlation and reason where available. |

## Lifecycle and quantity rules

- An accepted order is DRAFT and retains the accepted item, conversion and destination snapshots. Validation rechecks active masters and moves remaining draft demand to OPEN. Header amendment requires the current revision, keeps the original type and lines, and records a new address and route snapshot. An inactive conversion blocks validation and planning. A changed active conversion never rewrites accepted quantities.
- Holds and exceptions are overlays. Open blocking exceptions and active holds stop eligibility. Resolve them through the appropriate scoped command. Resolve downstream planning or allocation commitments before amending, cancelling, splitting or backordering.
- Cancellation can remove one line or all remaining demand. Full cancellation is terminal. Partial cancellation uses a positive base quantity. A split transfers selected quantities to a linked child order with equivalent base demand, preserving item, lot, ship dates, and the accepted destination and route. An exhausted parent becomes SPLIT. Both actions preserve the source line's original ordered quantity.
- Backordering defers full or partial open line demand. A fully deferred line becomes BACKORDERED. A partial backorder preserves the remaining open portion. An authorized operator reopens after review, or cancels the entire remaining line. The review date supports operational follow-up.
- Quantities retain six decimal places and exact base conversion. For a line, planned plus allocated plus cancelled plus split is at most ordered quantity. Shipped is at most packed, packed is at most picked, and picked is at most allocated. Active deferred demand cannot exceed the uncommitted remainder. Serial-controlled demand changes use whole base units. Wave release, picking, packing and shipping update protected counters through scoped domain commands. Completed shipments remain in historical allocation totals. Only commitments above shipped quantity block new planning. See the [Shipping quantity rules](shipping.md#lifecycle-and-quantity-rules).
- Hold commands use a HOLD reason, cancellation uses CANCELLATION, and split and backorder use OTHER. The commands require an active reason record and an operator note.

## Planning and policy

The latest explicit warehouse revision takes precedence over revision zero. Defaults use UTC, a seven-day forward horizon, full-order coverage, and a block on late ship dates and shortages. Priority limits, required routes, event codes, partial coverage, cancellation cutoff, splitting, backorders and aged-order thresholds can be configured per warehouse. Cancellation cutoff uses calendar days before the requested ship date. An empty allowed event list accepts all supplied event codes.

Eligibility checks the order and line lifecycle, remaining demand, existing commitments, holds, blocking exceptions, active mastered configuration, route and destination, local ship dates, event and priority, and eligible stock. It uses the scoped Inventory position projection and FEFO ordering, testing the requested lot and shelf-life minimum at the later of local today and requested ship date. Within a single order, preview quantities consume the running available amount so the same stock is counted once across its lines. Checks return a stable code, severity, explanation and optional line ID. BLOCK prevents the preview from qualifying. PARTIAL permits coverage of a positive portion when enabled. BACKORDER reports uncovered demand for review. A preview does not open a backorder, reserve stock, or assign a wave.

Bulk previews evaluate each order independently. Multiple previews can compete for the same units. The API masks a saved result when order revision, policy revision or warehouse calendar date changes. Stock availability and master data can change between evaluations. Future wave release must revalidate under the stock-commitment transaction.

## REST contract

The root is `/api/v1/outbound/tenants/{tenant}/warehouses/{warehouse}`. Discover accessible warehouses at `GET /api/v1/outbound/warehouses`. Lists accept zero-based `page`, `size` of 1–100, and a case-insensitive `q`. Relevant lists accept `status` and `parent` (order ID or batch ID according to the collection). Detail uses `GET /{resource}/{id}`. Numeric IDs and decimal quantities in response records are strings where needed for precision. State-changing requests with a required version return 428 without If-Match and 412 for stale versions. Invalid inputs return 400, conflicting state or replay payload returns 409, and unauthorized operations return 403.

| Route | Grant and request |
| --- | --- |
| `GET /orders`, `/lines`, `/holds`, `/exceptions`, `/backorders`, `/history`, `/splits`, `/cancellations`, `/address-snapshots`, `/route-snapshots`, `/eligibility-history`, `/dashboard`, `/aged-orders`, `/wave-eligible-orders` | `outbound.read`. Operational records, evidence and summaries. |
| `GET /types`, `/priorities`, `/service-levels`, `/items`, `/customers`, `/stores`, `/suppliers`, `/destinations`, `/routes`, `/reason-codes` | `outbound.read`. Active warehouse or tenant lookups. |
| `POST /orders` | `outbound.create`. `{code,header,lines}` and Idempotency-Key. |
| `POST /orders/external/{source}` | `outbound.import`. `{externalReference,code?,header,lines}` and Idempotency-Key. |
| `PUT /orders/{id}`, `POST /orders/{id}/validate` | `outbound.modify` and If-Match. Send the complete header on amendment. |
| `POST /orders/{id}/hold`, `POST /holds/{id}/release` | `outbound.hold` and If-Match. Place with `{reasonCodeId,notes}`, release with `{notes}`. |
| `POST /orders/{id}/cancel` | `outbound.cancel`, If-Match, Idempotency-Key and `{reasonCodeId,notes,lineId?,quantity?}`. |
| `POST /orders/{id}/split` | `outbound.split`, If-Match, Idempotency-Key and `{childCode,reasonCodeId,notes,lines:[{lineId,quantity}]}`. |
| `POST /orders/{id}/backorder`, `POST /backorders/{id}/reopen` | `outbound.backorder` and If-Match. Defer with `{lineId,quantity,reviewDate,reasonCodeId,notes}`, reopen with `{notes}`. |
| `POST /orders/{id}/exceptions`, `POST /exceptions/{id}/resolve` | `outbound.modify` and If-Match. Open with `{severity,notes}`, close with `{notes}`. |
| `POST /imports/{source}/json`, `POST /imports/{source}/csv` | `outbound.import` with Idempotency-Key. See format rules below. |
| `GET /import-batches`, `/import-records`, `/import-errors`; `POST /import-records/{id}/retry` | `outbound.import`. Retry a failed staged payload with If-Match. |
| `POST /eligibility`, `POST /selection-summary` | Use `{orderIds:[...]}`, up to 100. Requires `outbound.evaluate` for review and `outbound.read` for grouped base-UOM summaries. |
| `GET /policy`, `GET /policy-revisions`, `PUT /policy` | `outbound.read` for reads and `outbound.policy` for revisions. PUT requires the current revision in If-Match. |
| `GET /diagnostics` | `outbound.diagnostics`, with import-related findings visible to holders of `outbound.import` in the same scope. |

A header supplies `type, priority, serviceLevel, customer?, store?, supplier?, destinationWarehouseId?, destination?, route?, eventCode?, requestedShipDate, lateShipDate, deliveryDate?, deliveryInstructions?`. Master references are codes except for the transfer warehouse ID. A line supplies `lineReference, item, uom, quantity, lot?, minShelfLifeDays?`. Dates are ISO calendar dates. The master-derived customer or shipping address can substitute for an omitted entry when available.

Policy PUT accepts `timeZone, planningDays, requireRoute, maxPriorityRank, lateShipAction, allowPartial, shortageAction, allowSplit, cancellationDaysBeforeShip?, allowBackorder, ageWarningDays, eventCodes?`. Use an IANA time zone, `BLOCK` or `WARN` for late handling, and `BLOCK`, `PARTIAL` or `BACKORDER` for shortage handling.

## Import formats and amendments

JSON sends `{controlReference, orders:[{externalReference,header,lines}]}`. CSV sends `text/csv; charset=UTF-8` with `controlReference` as a query parameter. Use the header below, one row per demand line, and repeat identical header fields for all lines sharing an external reference. Quoted commas and escaped double quotes are supported within one line. The import limits are 300 orders per batch, 100 lines per order and 2 MB of characters.

```csv
external_reference,order_type,priority,service_level,customer,store,supplier,destination_warehouse_id,destination,route,event_code,requested_ship_date,late_ship_date,delivery_date,delivery_instructions,line_reference,item,uom,quantity,lot,min_shelf_life_days
```

Batch staging commits before processing. Each record commits its accepted order, archive, audit and events together, or records an independent error. Replaying an interrupted batch with the same idempotency key resumes pending records. Failed records retain attempts and can be retried after correcting master configuration. A different payload with the same scoped source reference returns a conflict in single intake and a failed record in a batch. Send corrections for new orders as a new batch after reviewing errors. For an already accepted order, use the conditional and audited header amendment. Demand changes require cancellation or splitting.

## Navigation and diagnostics

The planner link is `/outbound/planner?tenant={tenant}&warehouse={warehouse}`. Its stable filters are `q`, `orderType`, `route`, `destination`, `eventCode`, `priority`, `requestedShipDate`, `lateShipDate`, `status`, `eligibility`, `sort`, and `page`. Filters are available on order search and wave-eligible search. Use master codes, exact ISO dates, eligibility values ELIGIBLE, BLOCKED and UNEVALUATED, and sort values priority, requested, late, code and recent. Open an order at `/outbound/order-details?tenant={tenant}&warehouse={warehouse}&record={orderId}`. Use `parent={orderId}` for child collections such as `/outbound/lines` or `/outbound/history`.

The read-only diagnostics API and [bounded SQL templates](outbound-diagnostics.sql) distinguish missing or stale planner previews, active holds, missing routes, failed imports, duplicate references, aging, window violations, master or UOM configuration problems, fulfillment anomalies and missing confirmations. These are deterministic facts available to a future Copilot. The SQL templates take bound tenant and warehouse variables and require a trusted support identity. User-facing applications use the scoped API.

## Versioned durable events

The outbox envelope includes tenant, warehouse, aggregate type `outbound_order`, aggregate ID, record ID, correlation, time and payload. Use the outbox ID to deduplicate delivery. Payload schema version 1 includes order ID, code, order version, source, external reference and status. Header and line state mutations, audit and event rows commit together.

| Event | Additional payload |
| --- | --- |
| `outbound.order.created` | Line count |
| `outbound.order.imported`, `outbound.order.validated` | Source/order envelope, linked via correlation |
| `outbound.order.updated` | Order revision and optional backorder or exception action/reference |
| `outbound.order.held`, `outbound.order.hold.released` | Hold record and reason IDs |
| `outbound.order.cancelled` | Affected line count and reason ID |
| `outbound.order.split` | Child order and reason IDs |
| `outbound.order.backordered` | Backorder/line IDs, quantity and reason ID |
| `outbound.order.eligibility.changed` | Eligibility decision, policy revision, evaluation ID, warehouse date, and diagnostic codes |

The [Waves module](waves.md) creates inventory commitments for validated orders and prevents commercial changes that conflict with active commitments. Transfer execution, in-transit accounting, Kafka and live RMS/OMS transport are later milestones.
