# Enterprise Inventory Management

Inventory runs in the local Spring Boot modular monolith. It uses PostgreSQL, Flyway, the existing Keycloak realm, and the Inventory workspace in React. The [inbound contract](inbound.md) covers the upstream receipts and putaway tasks that establish inventory.

## Warehouse setup

1. Sign in through Keycloak and select **Inventory**. Pick a warehouse assigned to your account.
2. Activate item assignments and configure operating locations and capacity in Master Data and Inbound. Receipt scans create the initial balances. Confirm putaway into active storage to make eligible stock available.
3. Review **Inventory Summary → Inventory Policy** to set the reasoned adjustment approval threshold, expiry restrictions, aging cutoffs, and reconciliation window. Supply the current policy revision when saving.
4. Configure active ADJUSTMENT and HOLD reason codes in Master Data. Grant inventory operators `inventory.read` and only the operation permissions they need. A blind-count role can use `inventory.count` alone. Give separate approvers `inventory.approve` and inventory read access where they also review adjustments. Scoped `audit.read` opens event details.

## Storage model

| Migration | Tables and read models | Purpose |
| --- | --- | --- |
| V18 | Existing `inventory_balance`, `inventory_transaction`, `inventory_lpn`, `lpn_detail`, `inventory_lot`, `inventory_serial`; new `inventory_status_definition`, `inventory_policy`, `position` | Current quantity, scope, immutable signed deltas, decimal precision, state and policy. Backfills signed deltas and quantity history for Phase 6 rows. |
| V19 | `demand_reference`, `reservation`, `reservation_history` | Scoped item and demand anchor; original, remaining and consumed base quantities; expiration timestamp; operation history. |
| V20 | Existing `inventory_hold`; new `hold_history`, `adjustment`, `adjustment_line`, `adjustment_serial` | Hold scope and quantity, reason, release actor, and history. Adjustment headers link requester, approver and reason. Position IDs, version, before/after and signed delta identify each correction. |
| V21 | `movement_request`, `movement_line`, `movement_serial`, `movement_history`, `transfer_request` | Planned and actual effects, scanner assignments, and reserved destination capacity. Transfer drafts store separate source and destination scope. |
| V22 | `count_plan`, `count_location`, `count_task`, `count_result`, `count_variance`, `physical_session` | Schedule, scope, operational count lock, blind task, immutable result by attempt, variance and optional linked adjustment. |
| V23 | `stock_snapshot`, `snapshot_line`, `reconciliation_session`, `external_snapshot_line`, `reconciliation_detail`, `reconciliation_evidence`, `aging_position`, `expiry_alert` | Immutable item-quantity snapshot and watermark, raw normalized imports with source and timestamp, review state and dated evidence. Aging and expiry derive from positive position quantities. |
| V24 | `diagnostic_finding` | Fixed, read-only rules with entity, reference, timestamp, correlation and reason code where recorded. |

Each stock position refers to one LPN detail, warehouse location, and stock status. Its detail supplies item, lot when applicable, and received date. A transaction links the same scoped position, action, source and destination, actor and correlation ID. `quantity` on the ledger is a positive magnitude. `stock_delta` is signed and `after_quantity = prior_quantity + stock_delta`. Its optional `reference_type`, `reference_id` and `peer_balance_id` identify the originating operation and complementary split when applicable. Numeric quantity uses six decimals. Serial-controlled mutations require one distinct serial per whole base unit.

Every physical change acquires the warehouse operating lock. In the same transaction it revalidates scope, state, version and commitments, updates balances, writes immutable ledger and audit rows, and inserts any durable outbox event. Negative balances are forbidden. The sum of signed entries for a position equals the current physical balance. Whole moves and status changes have zero delta. A split pairs equal and opposite ledger deltas. Availability is physical on-hand less live reservations and holds on eligible active storage positions. Receiving, quarantined and blocked stock, planned moves and count-locked locations expose zero allocatable quantity. The expiry policy decides whether an already expired lot can allocate. Availability lists order by FEFO, then by received time and ID.

Replenishment may relocate the same active reservation and preserve its remaining quantity. Confirmed picked, packed, staged and loaded stock uses OUTBOUND disposition and remains physically on-hand with zero allocatable availability. Execution moves and reversals use the same ledger and serial identities. Shipment confirmation posts the exact negative `SHIP` delta against each loaded balance and retires any associated serials. Dispatch records gate departure after reconciliation. See the [execution quantity contract](execution.md#task-and-inventory-invariants) and [Shipping quantity rules](shipping.md#lifecycle-and-quantity-rules).

## Operating rules

- Demand references are unique within their issuer type, warehouse and item. A reservation can cover part of a request when explicitly allowed. It counts toward demand and supply only while live, and its consumption history remains accounted against demand. Release, cancel, and expiry write terminal history. Expired reservations stop affecting availability immediately. An operator can record the expiration transition.
- Adjustments enter PENDING or APPROVED according to the selected policy. A request whose total absolute adjustment exceeds the threshold needs independent approval. Approved execution checks the original stock version, location capacity, and existing commitments. It records the physical change once. Count variances always require approval, including corrections below the threshold.
- Manual holds on item, location, lot or LPN apply to matching positions. A hold against a single position can cover part of its physical quantity. Reject holds that would encroach on an existing commitment instead of silently deallocating it. One active hold per position keeps hold quantities unambiguous. Manual releases are scoped separately from quality inspection transitions.
- A movement starts in PLANNED and holds capacity. The assigned operator scans the LPN and destination in IN_PROGRESS. Confirmation revalidates the location and quantity. Cancellation and exception release the reservations. Full movements preserve the LPN. A split moves a positive subset into a distinct new LPN and retains item, lot and serial evidence.
- A cycle count can be scheduled or opened ad hoc with explicit location scope and optional item selection. Opening takes an exclusive location lock and rejects active movement or putaway work affecting that location. Receiving, moves, manual adjustments and consumption are blocked there until closure. Tasks contain no expected quantity in the counter API. The counter claims a task before scanning. A separate approver can request a recount or post a variance correction. A physical session counts every item in its selected locations. An empty-location task confirms zero. Unexpected unregistered LPNs require investigation and may require cancelling the plan, registering stock through receiving, and opening a new count.
- Aging compares the received date with the current UTC date. The warehouse policy determines recent, aging, and old buckets. Near-expiry alerts and expired restrictions use the lot expiry date and the configured horizon. These are live reports.

## REST API

The root is `/api/v1/inventory/tenants/{tenant}/warehouses/{warehouse}`. Warehouse discovery is `GET /api/v1/inventory/warehouses`. Every route requires a signed Keycloak bearer token and an enabled WarehouseOS identity. Lists accept `page` (zero-based), `size`, `q`, and resource-specific `status`. Some child lists accept `parent` to filter by the related ID. Detail routes use `GET /{resource}/{id}`. When creating or updating, follow the headers below. A stale If-Match returns 412. A state, duplicate reference, scope-valid stock or capacity conflict returns 409. Missing or invalid input returns 400, and missing permission returns 403.

| Read collections | Grant |
| --- | --- |
| `summary`, `details`, `locations`, `availability`, `lpns`, `lots`, `serials`, `transactions`, `stock-locations`, `storage`, `items`, `reason-codes` | `inventory.read` |
| `demands`, `reservations`, `reservation-history`, `adjustments`, `adjustment-lines`, `holds`, `hold-history`, `movements`, `movement-lines`, `movement-history`, `transfers`, `aging`, `expiry-alerts`, `policy`, `policy-revisions`, `diagnostics` | `inventory.read` |
| `count-plans`, `cycle-plans`, `physical-sessions`, `count-tasks`, `count-results`, `count-locations`, `count-items` | `inventory.count` |
| `count-variances` | `inventory.approve` |
| `snapshots`, `snapshot-lines`, `reconciliations`, `external-lines`, `reconciliation-details`, `reconciliation-evidence` | `inventory.reconcile` |

| Mutation | Body or transition | Grant | Concurrency |
| --- | --- | --- | --- |
| `PUT policy` | `adjustmentThreshold`, `restrictExpired`, `nearExpiryDays`, `ageYoungDays`, `ageOldDays`, `reconciliationWindowMinutes` | `inventory.policy` | If-Match revision |
| `POST demands` | `itemId, source, reference, quantity` | `inventory.reserve` | Unique business reference |
| `POST reservations` | `demandId, balanceId, quantity, allowPartial, expiresAt` | `inventory.reserve` | Idempotency-Key |
| `POST reservations/{id}/consume` | `quantity, serials` | `inventory.reserve` | If-Match and Idempotency-Key |
| `POST reservations/{id}/{cancel\|release\|expire}` | Records terminal transition | `inventory.reserve` | If-Match |
| `POST adjustments` | `reasonCodeId, justification, lines[{balanceId, delta, serials}]` | `inventory.adjust` | Idempotency-Key |
| `POST adjustments/{id}/{approve\|reject}` | Independent review | `inventory.approve` | If-Match |
| `POST adjustments/{id}/execute` | Apply approved lines | `inventory.adjust` | If-Match and Idempotency-Key |
| `POST holds`, `POST holds/{id}/release` | Place with stock selectors, optional quantity, `reasonCodeId` and `justification`. Release an active manual hold. | `inventory.hold` or `inventory.release` | Idempotency-Key for placement, If-Match for release |
| `POST movements` | `lpnId` for a whole move, or `balanceId` and optional `quantity, splitLpnCode, serials`. Supply `destinationLocationId`. | `inventory.move` | Idempotency-Key |
| `POST movements/{id}/{start\|confirm\|cancel\|exception}` | Confirm with scanned `lpn, destination`. Supply `notes` for an exception. | `inventory.move` | If-Match |
| `POST transfers` | `destinationWarehouseId, itemId, externalReference, quantity` | `inventory.move` in both warehouses | Idempotency-Key |
| `POST count-plans`, `POST count-plans/{id}/{open\|complete\|cancel}` | `code, kind, scheduledAt?, itemId?, locationIds[]`. The kind is CYCLE or PHYSICAL. | `inventory.count` | Unique plan code; If-Match for transitions |
| `POST count-tasks/{id}/{start\|submit}` | Assign to current operator, then scan `location, lpn, quantity` | `inventory.count` | If-Match, Idempotency-Key for submit |
| `POST count-variances/{id}/{recount\|approve}` | Approval requires `reasonCodeId, notes` and serials for controlled deltas. | `inventory.approve` | If-Match |
| `POST snapshots`, `POST reconciliations`, `POST reconciliations/csv` | Capture with `controlReference` or import external observations. | `inventory.reconcile` | Idempotency-Key, unique control reference |
| `POST reconciliations/{id}/resolve` | `note` | `inventory.reconcile` | If-Match |

## External snapshots

Use JSON `{localSnapshotId, source, observedAt, controlReference, lines:[{item,uom,quantity}]}`. `observedAt` is ISO 8601 with an offset. For CSV, send the same metadata as query parameters and send UTF-8 `text/csv` with header `item,uom,quantity`. Quoted fields and escaped quotes are supported within one record line. Imports cap the input at 5,000 rows and CSV at 1 MiB of characters. An empty set is valid evidence for an external source that reported no inventory.

Items resolve to the active warehouse assignment by SKU or unambiguous master external ID. Active UOM factors convert to six-decimal base quantities without rounding. Raw duplicate rows are preserved as evidence. They are excluded from quantity comparison until investigated. Session status starts MATCHED or REVIEW and can be RESOLVED with a review note. Findings include missing rows on either side, raw quantity difference, duplicate, invalid mapping or UOM, timing difference, pending receipt confirmation, and unexplained residual. Evidence records signed ledger deltas between snapshot times and relevant receipt IDs. Comparison is point-in-time and subtracts the interval from WMS stock for an older external snapshot, or adds it for a newer one. The reconciliation role cannot adjust stock through this workflow.

## Event contracts and diagnostics

Each `event.outbox_event` row is durable. The envelope carries `id, tenant_id, warehouse_id, event_type, aggregate_type, aggregate_id, correlation_id, created_at, payload`. Consumers use the row ID as the durable deduplication key. Retrying supported writes with the same warehouse operation and Idempotency-Key returns the original outcome, and optimistic transitions reject stale replays. Correlation IDs link corresponding audit, ledger and diagnostic evidence.

| Event types | Payload |
| --- | --- |
| `inventory.adjustment.requested`, `inventory.adjustment.approved` | Adjustment header with revision, reason and operator fields |
| `inventory.adjusted` | Adjustment ID, reason and executed lines with balance, delta and before/after quantities |
| `inventory.moved` | Confirmed movement record with LPN, source, destination, assignee and optional split LPN |
| `inventory.held`, `inventory.hold.released` | Hold record with reason, actor, balance and affected quantity |
| `inventory.reserved`, `inventory.reservation.released` | Reservation record with demand, balance, remaining quantity and state |
| `inventory.count.completed`, `inventory.variance.approved` | Closed count plan or approved variance with linked adjustment |
| `inventory.reconciliation.completed` | Source metadata, matched or review status, compare count and snapshot link |

Diagnostic findings apply fixed PostgreSQL rules. `GET diagnostics` reads only the requested scope. The count, approval and reconciliation branches additionally check the corresponding grants. Findings may have a blank reason or correlation ID when an older source record lacks that data. Invariants and rules are suitable for read-only incident evidence. An AI copilot can later summarize evidence through the scoped API. Users cannot submit SQL through the application.

[Bound SQL templates](inventory-diagnostics.sql) for trusted support run directly on PostgreSQL with a read-only account and an explicit warehouse and tenant. Retain authorization in any tool or automated integration that presents these results.

## Deferred work

Cross-warehouse transfers are drafts. In-transit accounting, outbound allocation, automated expiry sweeps, actual RMS integration, external outbox delivery, and AI interpretation or recovery workflows remain later milestones. The test harness runs PostgreSQL and Keycloak locally without Docker.
