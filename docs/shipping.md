# Loading, shipping and dispatch

The Shipping workspace extends confirmed staging through trailer loading, inventory deduction and gate departure. It uses the existing Spring Boot modular monolith, Keycloak sessions, PostgreSQL inventory ledger, work tasks, outbound fulfillment, audit and transactional outbox.

## Data dictionary

Every record is scoped by `tenant_id` and `warehouse_id`. Mutable business records carry an optimistic `version`. Immutable evidence carries the actor, timestamp and request correlation ID where applicable. Quantities use base UOM with six decimal places.

| Migration | Tables and views | Purpose |
| --- | --- | --- |
| V39 | `shipping.policy` | Shipping policy revisions for partial shipment, required seal and required current manifest. |
| V39 | `shipping.shipment`, `shipment_carton`, `shipment_line` | Shipment window, carrier, accepted route, destination, service, priority and policy snapshots. Carton membership identifies the confirmed staged LPN and is exclusive while active. Each line preserves accepted packing content, base quantity, order line and wave allocation. |
| V39 | `shipping.shipment_history`, `tracking_history` | Immutable lifecycle changes and internal tracking events with actor and correlation references. |
| V39 | `loading.load_header`, `load_shipment`, `assignment`, `scan` | Load and appointment, membership, carton, source staging location, measured weight and volume, assigned quantities, and accepted or rejected scans. A carton has at most one active assignment. |
| V39 | `yard.trailer`, `trailer_visit`, `gate`, `gate_transaction`, `visit_history`, `inbound.dock_appointment` | Equipment capacities and constraints, trailer visit, registered facility gate, arrival and departure, visit history and shared dock scheduling. `direction` distinguishes inbound from outbound and outbound appointments link a visit. |
| V40 | `loading.verification`, `verification_finding`, `closure`, `reopening`, `yard.trailer_seal`, `shipping.exception` | Verification results capture the load and policy revisions, evidence digest, expected and loaded totals, and findings. A closure cites its verification and optional seal. Reopening records the authorized reason against that closure. The assignment has a scoped `task.work_task` link for loading. |
| V41 | `shipping.confirmation`, `confirmation_line`, `confirmation_failure` | One successful confirmation per shipment, linked to a closure. Each proof line identifies its shipment line, exact positive quantity and unique negative `SHIP` inventory transaction. Failed attempts have independent evidence after rollback. |
| V42 | `transport.document`, `dispatch` | Immutable internal document content, evidence digest, type and revision. Dispatch links a load, visit, departure gate, closure and applicable manifest revision. |
| V43 | `shipping.shipment_progress`, `loading.load_progress`, `shipping.order_progress`, `shipping.finding` | Scoped operational quantities, dispatch status and structured findings. Existing wave and task projections carry the shipping lifecycle. |
| V44 | `packing.carton.execution_location_id`, `dock_profile_location_id` | Generated scoped location references. Open, sealed and staged cartons reference execution locations. Loaded and shipped cartons reference the shared operating profile that served as the dock. |
| V45 | `task.execution_finding` | Reconciles cumulative order-line counters to allocation, picking and packing evidence across waves. Staging event checks retain the wave attributed by the carton contents. |

## Lifecycle and quantity rules

1. **Plan shipment.** Select confirmed staged cartons from one order or multiple orders sharing destination, route, service and compatible dates. Shipment plans may cover full outstanding demand or partial demand authorized by both shipping and outbound policy. Repeated requests with the same key and payload return the recorded result. A reused key with a different payload conflicts.
2. **Plan load and occupy a dock.** Register a carrier trailer and scan or record arrival at a scoped gate. Schedule and activate an outbound appointment. Inbound and outbound share schedule conflict and active occupancy checks. Create a load with explicit shipment IDs or select by route, destination and service level, in deterministic priority, window and ID order. A load is exclusive to a visit while open or closed. Measured carton weight and volume consume one shared trailer budget. Cartons fit upright with an optional footprint rotation. Palletized contents require compatible equipment. Hazardous stock requires trailer permission. Temperature-controlled items require reefer equipment, mastered temperature limits and a recorded compatible visit temperature.
3. **Scan and verify.** RF inputs identify trailer, dock and carton LPN or printed carton barcode. Loading moves the carton and each covered position from its confirmed staging location to the assigned dock. Unloading requires separate permission and a reason and returns it to its original eligible staging location. Both preserve physical stock and OUTBOUND disposition. Only an unshipped carton back at staging can be removed from a partially authorized shipment. The remaining carton selection must be nonempty. Verification reports missing or unexpected evidence, incompatibility, damage, unresolved exceptions, and invalid stock or commitments.
4. **Close.** Closure requires the current load revision, a passing verification matching the current fingerprint and policy, and a seal when required. An authorized reopen invalidates that closure and requires re-verification and a fresh seal upon reclosure. Reopening is permitted before any shipment on the load has been confirmed. A load can be cancelled while open after any loaded cartons have returned to staging.
5. **Confirm shipment.** Supply the current shipment revision, idempotency key and explicit confirmation. The transaction validates load closure, accepted scans, carton inventory, allocation and stock provenance, the shipping window, holds and commitments. Each exact scoped carton content balance receives one negative ledger posting. Its owned serials are retired. A narrow SQL function reconciles the ledger and immutable proof before incrementing protected fulfillment counters. Successful confirmation, state changes, audit and outbox commit together. Stale revisions fail with 412. Retrying a successful confirmation with its original key returns the original proof.
6. **Dispatch.** Generate a current load manifest after shipment confirmations when policy requires it. Departure rechecks closure, all confirmations, unresolved exceptions, gate authorization and seal. Dispatch records the gate departure, completes the appointment, and leaves physical on-hand unchanged.

The accounting invariants are `0 ≤ shipped ≤ packed ≤ picked ≤ allocated` and `planned + allocated + cancelled + split ≤ ordered`. Outstanding demand is ordered minus cancelled, split and shipped. Backorders represent part of outstanding demand. Allocated quantities include historical shipped stock. A new commitment uses the shipped quantity as the historical floor and considers only live commitments. An order is partially shipped while confirmed units and outstanding demand coexist. A wave completes when its active allocation has been accounted for by shipment and required execution tasks are terminal. Shipment proof never deducts an already confirmed balance a second time.

The warehouse's latest shipping and outbound revisions govern new work. Revision zero requires seal and manifest and permits full shipment only. Partial shipment requires both policies plus an explicit shipment flag. Orders contribute accepted route, destination, service level and requested and late dates. The outbound policy supplies the warehouse IANA timezone, and the shipment and dock windows must overlap. The shared operating-row lock serializes planning, scan, inventory, shipment and dispatch mutations for a warehouse. Fine-grained scaling and throughput need separate benchmarks.

## REST API and navigation

The scoped prefix is `/api/v1/shipping/tenants/{tenant}/warehouses/{warehouse}`. `GET /api/v1/shipping/warehouses` lists warehouse assignments. Collections support `q`, `page`, `size` and the view's `status` or `parent` where applicable. Detail is `GET /{resource}/{id}`. Shipment lists sort by priority, start and ID. Findings sort by observed time and ID descending. Every read and write resolves the live grant and warehouse assignment. Collection and detail reads use `shipping.read` except diagnostics, which use `shipping.diagnostics`.

| Mutation | Permission |
| --- | --- |
| `POST /shipments`, `POST /shipments/{id}/cancel` | `shipping.plan` |
| `POST /loads`, `POST /loads/{id}/assign`, `POST /loads/{id}/cancel` | `shipping.load_plan` |
| `POST /trailers`, `PUT /gates/{facilityLocationId}`, `POST /visits`, `POST /appointments`, `POST /appointments/{id}/{activate,release}` | `shipping.yard` |
| `POST /loads/{id}/rf/load`, `POST /loads/{id}/rf/unload` | `shipping.load`, `shipping.unload` respectively |
| `POST /loads/{id}/verify`, `POST /loads/{id}/short`, `POST /exceptions/{id}/resolve` | `shipping.verify` |
| `POST /loads/{id}/exceptions` | `shipping.load` |
| `POST /loads/{id}/close`, `POST /loads/{id}/reopen` | `shipping.close`, `shipping.reopen` respectively |
| `POST /shipments/{id}/confirm` with `{"confirmed":true}` | `shipping.confirm` |
| `POST /loads/{id}/dispatch`, `POST /documents` | `shipping.dispatch`, `shipping.documents` respectively |
| `PUT /policies` | `shipping.configure` |

Revision-bearing mutations use a quoted `If-Match`. Idempotent commands require an `Idempotency-Key`. Missing revision headers fail with 428. State, capacity or conflicting key errors use 409. Validation errors use 400, permission failures 403, and unavailable scoped records 404.

The frontend exposes stable `/shipping/{view}?tenant={id}&warehouse={id}` URLs with optional `q`, `status`, `parent` and `record`. Stable navigation IDs include `OUTBOUND_SHIPPING_DASHBOARD`, `OUTBOUND_SHIPMENT_PLANNER`, `OUTBOUND_LOAD_PLANNER`, `OUTBOUND_RF_LOADING`, `OUTBOUND_SHIPMENT_CONFIRMATION`, `OUTBOUND_DISPATCH_WORKBENCH` and `OUTBOUND_SHIPPING_DIAGNOSTICS`. Document details show and download internal text for load manifests, carton manifests, packing lists, shipment summaries, dispatch summaries and draft bills of lading.

## Events and diagnostics

All contracts use outbox version 1 with event, tenant, warehouse, aggregate, actor, occurrence time and correlation metadata. Evidence IDs are business references scoped to the same warehouse. Consumers should deduplicate on event ID.

| Events | Aggregate and references |
| --- | --- |
| `shipment.created` | Shipment with route, carrier, destination, window, policy and outbound revisions. |
| `load.created`, `load.assigned`, `trailer.assigned` | Load or carton assignment with shipment, visit, dock appointment or carton identifiers. |
| `carton.loaded`, `carton.unloaded` | Load assignment with accepted scan, actor, carton and load. |
| `load.verified`, `load.exception.detected` | Verification result or exception with load and evidence identifiers, diagnostic code or pass result. |
| `trailer.closed`, `trailer.reopened` | Load with closure ID and revision. |
| `shipment.confirmed`, `inventory.shipped` | Shipment confirmation and individual negative ledger postings, sharing the transaction and correlation ID. |
| `order.partially.shipped`, `order.shipped`, `wave.completed` | Order progress or wave lifecycle after confirmed stock deduction. |
| `trailer.dispatched` | Gate departure with load, visit, closure, trailer and manifest references where required. |
| `shipment.confirmation.failed` | Failure evidence recorded after the attempted stock transaction rolls back. |

`GET /diagnostics` exposes scoped codes for missing staged cartons, multiple active assignments, incomplete loading, failed closure, missing confirmation, mismatched or missing ledger proof, outstanding reservations, inconsistent fulfillment, incomplete waves, missing shipment events, and confirmed shipments awaiting dispatch. Codes, business references, timestamps and correlation IDs support cross-checking with audit and outbox. Use the [bounded read-only psql diagnostics](shipping-diagnostics.sql) against a known scoped warehouse. These queries use a five-second statement limit and at most 100 rows per result.

Carrier certification, labels and printer delivery, live carrier tracking, Kafka publication, route optimization, physical temperature telemetry, transfer and in-transit accounting, and AI execution remain deferred. Internal documents use recorded warehouse evidence and are intended for local operational review.
