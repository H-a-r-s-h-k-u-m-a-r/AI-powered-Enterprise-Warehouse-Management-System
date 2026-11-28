# Picking and packing execution

Execution starts with a released wave. Operators claim work, confirm physical inventory through RF scans, and stage sealed cartons for the shipping milestone. Windows local development uses the existing PostgreSQL cluster and Keycloak realm.

## Operating setup

1. Configure active storage and pick faces through Inbound and Waves. Use dedicated facility locations for a pick buffer, packing station and staging. In Execution, set their unit capacities and applicable hazard, route and destination restrictions.
2. Configure carton types and active item dimensions. The optional packing item rule supplies upright orientation, fragility and hazardous-material compatibility group. Reserve separate cartons where the rules require it.
3. Release a wave against real stock. Create an order-specific tote at a pick buffer. Assign or claim a pick task and start it before confirming.
4. Start a packing session for the order at an authorized station. Confirm item quantities out of the picked tote, weigh and seal the carton, generate its internal label, and assign and confirm staging.

## Data dictionary

| Relations | Ownership and evidence |
| --- | --- |
| `task.work_task`, `task.task_status_history` | Existing task and append-only action history. The task carries the assignee, priority, status and version. New history entries include prior status, actor and correlation. |
| `task.work_group`, `task.work_group_member`, `task.execution_dependency`, `task.execution_exception` | Ordered list, batch or zone pick membership, task prerequisite, cancellation evidence for a dependency, and immutable worker issues. |
| `task.execution_location` | Facility location dedicated to pick buffer, packing station or staging. Stores base-unit capacity, activation, and hazard, route and destination restrictions. |
| `replenishment.request`, `replenishment.confirmation` | Reservation-backed transfer from a reserve balance to a configured pick face. Stores related wave, allocation, dependency, capacity reserved, and final destination balance. |
| `picking.container`, `picking.confirmation`, `picking.reversal` | Order-specific tote LPN and immutable quantity evidence linking a pick task, allocation, source, destination, item scan and packaging factor. Reversals reference one complete unpacked confirmation. |
| `picking.short_pick`, `picking.short_pick_resolution` | Undisposed outstanding quantity and source evidence, with linked retry, recount, replacement balance, replenishment or backorder history. |
| `picking.effective_confirmation`, `picking.effective_allocation` | Net pick evidence and active demand after authorized reversals and backorder dispositions. |
| `packing.station_session`, `packing.carton_type`, `packing.item_rule` | One open order session per station, a frozen carton specification once used, and scoped orientation, fragility and hazard rules. |
| `packing.cartonization_plan`, `packing.cartonization_line`, `packing.cartonization_candidate` | Selected pick evidence, base quantity, packaging unit, candidate specifications and verdict, computed geometry, and recommended carton type. |
| `packing.carton`, `packing.carton_content`, `packing.reversal`, `packing.effective_content` | Order carton LPN, seal and measured dimensions, matching pick and physical balance links, and net content after controlled returns to the tote. |
| `packing.carton_history`, `packing.exception` | Immutable carton transition and discrepancy history. |
| `packing.label_request`, `packing.label_generation` | Stable internal pick or carton identifier and separately authorized generation and reprint history. |
| `packing.staging_assignment`, `packing.staging_confirmation` | Sealed carton, destination and reserved capacity, then immutable proof of relocation. |
| `wave.execution_progress`, `task.execution_finding` | Scoped derived execution state, quantity totals and operational evidence. Neither projection creates fulfillment facts. |

All operational foreign keys use the applicable scope and quantities preserve six base-unit decimals. Warehouse writes begin with the shared operating-row lock. The worker claim uses the current task revision and confirms exclusive ownership. Assignment and start permissions are independent of operation-specific execution authority.

## Task and inventory invariants

- A pick normally moves from READY to ASSIGNED to IN_PROGRESS. Each partial scan advances the task version. The final scan completes it. Hold and resume preserve the prior state. A blocked task needs its completed prerequisite before scanning. Task list, batch and zone groups organize independently claimable picks.
- A replenishment request selects an already committed reserve balance for an unclaimed released pick. It reserves destination capacity and blocks the pick. RF confirmation moves the reserved remainder with paired ledger deltas and relocates the same reservation ID. A strict Phase 9 shortage with no committed allocation remains in planning until stock can be committed.
- Picking consumes only the source reservation remainder and moves equal physical units into the order’s tote. Pick, pack and staging balances remain OUTBOUND and unavailable for allocation. Serial scans move the existing serial’s identity and lot provenance. Picks require the exact source location, LPN and lot when applicable. CASE uses full packaging multiples. PALLET moves the entire eligible reserved pallet.
- A short pick records the full outstanding remainder after any partial confirmations. An authorized operator can retry it, link a scoped count, reserve a replacement position under the same reservation, transfer the reservation through replenishment, or backorder the remainder. Suspect physical stock is held before making it available again. Corrections to on-hand still use approved Inventory adjustments. Backorder disposition requires the active outbound policy and an active reason. An existing open backorder on the same line needs resolution before another is created.
- An unpacked, fully identifiable pick confirmation can be reversed to the original source while its reservation is live and the stock, serial, lot and capacity checks pass. Packed articles must first return from an open carton to the original tote via an authorized reversal. Reversals are separate immutable records. Wave cancellation remains limited to unstarted, unchanged release work.
- Packing moves only a confirmed, unpacked pick from that order’s tote into the carton. Packing confirmation advances the protected packed counter. Authorized carton reopening restores an open state and records a reason. A sealed carton with a staging assignment can reopen after that assignment is cancelled.
- Staging capacity counts physical stock plus outstanding assignments. The confirm command matches the scanned carton and destination to the order route and destination restrictions and moves every content balance in one transaction. Shipping then uses confirmed staging evidence and conserves stock through RF loading. See [Loading, shipping and dispatch](shipping.md).

**Quantity definitions** `allocated_quantity` is net committed demand after short-pick dispositions. `picked_quantity` is committed quantity confirmed into totes, minus authorized pick reversals. `packed_quantity` is carton content quantity after unpack reversals. `staged_quantity` includes cartons that have passed staging and advanced to loading or shipment. The live reservation covers allocated work still awaiting picking. Wave progress follows the confirmed totals and task state. READY_FOR_SHIPMENT means all remaining committed units have passed staging. COMPLETE wave work reaches COMPLETED through actual shipment proof.

Physical on-hand is conserved through equal and opposite ledger entries or zero-delta location moves. Scoped database functions validate the underlying physical evidence and quantity ceilings before changing outbound counters. The runtime account lacks direct allocation, pick and pack counter update grants. The warehouse lock serializes conflicting work within a warehouse. Throughput and finer-grained locks are unbenchmarked.

## Cartonization and labels

Cartonization tests allowed axis-aligned orientations and fits whole packing units side by side. It also checks aggregate utilization, gross weight including tare, fragility, and hazardous-material compatibility. This conservative placement may reject some valid arrangements. Candidates retain the verdict and the carton type revision. The manual override requires a separate permission and a reason, and is available for incomplete geometry. Known dimensional, weight and compatibility failures remain binding.

Printable internal labels carry a Code 39 symbol and human-readable identifier. A pick label uses `P-{taskId}` and a carton label uses `C-{cartonId}`. Generate and reprint APIs return the label image and record the actor and correlation. Printer delivery, carrier certification and tracking number assignment remain deferred. [Code 39 pattern reference](https://github.com/zxing/zxing/blob/master/core/src/main/java/com/google/zxing/oned/Code39Reader.java)

## REST and navigation

API prefix `/api/v1/execution/tenants/{tenant}/warehouses/{warehouse}`. Use `GET /api/v1/execution/warehouses` for permitted scopes. List endpoints accept `page`, `size`, `q`, and resource-specific `parent` and `status`. Tasks also accept `taskType=PICK|REPLENISH`. Existing mutations use `If-Match`. Scan, movement, reversal, label and recovery commands use an `Idempotency-Key`.

| API | Scoped permission |
| --- | --- |
| `GET /tasks`, `/dashboard`, `/groups`, `/group-members`, `/dependencies`, `/exceptions`, `/history` | `execution.read` |
| `POST /groups`, `POST /tasks/{id}/assign`, `/hold`, `/resume` | `execution.assign` |
| `POST /tasks/{id}/claim`, `/start`, `/exception` | `execution.read` and the task’s execution permission |
| `GET /replenishment`, `/replenishment-history`, `/pick-faces`; `POST /replenishment`, `/{id}/confirm`, `/{id}/cancel` | Read, replenish, or resolve as applicable |
| `POST /pick-containers`, `POST /tasks/{id}/pick`, `/short`; `GET /pick-confirmations`, `/pick-reversals`, `/short-picks`, `/short-pick-history` | `execution.pick` for work and `execution.read` for reads |
| `POST /short-picks/{id}/resolve`, `POST /pick-confirmations/{id}/reverse` | `execution.resolve` |
| `PUT /locations/{id}`, `/carton-types`, `/packing-item-rules/{id}` | `execution.configure` |
| `POST /packing-sessions`, `/{id}/close`; `POST /cartonization`, `/cartons`, `/cartons/{id}/pack`, `/seal`, `/exception` | `execution.pack` |
| `POST /cartons/{id}/reopen`, `/contents/{content}/reverse` | `execution.reopen` |
| `POST /labels`, `/labels/{id}/reprint` | `execution.pick` or `execution.pack` for generation and `execution.reprint` for reprints |
| `POST /staging`, `/staging/{id}/confirm`, `/cancel` | `execution.stage` |
| `GET /packing-sessions`, `/cartonization`, `/cartonization-candidates`, `/cartons`, `/carton-contents`, `/carton-history`, `/packing-exceptions`, `/labels`, `/label-history`, `/staging`, `/staging-history`, `/wave-progress` | `execution.read` |
| `GET /diagnostics` | `execution.diagnostics` |

Stable routes use `/execution/{view}?tenant={tenant}&warehouse={warehouse}`. Use `record` to select a record or `parent` to scope related tables. `EXECUTION_RF_PICKING` points to `/execution/rf-picking`, and `EXECUTION_WAVE_MONITOR` points to `/execution/wave-progress`. The full navigation IDs are declared in the React workspace metadata.

## Events and diagnostics

The durable outbox records schema version 1 with tenant, warehouse, aggregate ID, actor evidence, timestamp and correlation. Deduplicate by outbox ID. Physical movements also emit the standard Inventory events.

| Events | Originating evidence |
| --- | --- |
| `task.assigned`, `task.started` | Work task, assignee, state, version and priority |
| `replenishment.task.created`, `replenishment.completed` | Request, prerequisite, allocation, reservation, source, destination and quantity |
| `pick.confirmed`, `pick.completed`, `pick.shortage.detected`, `pick.reversed` | Confirmation, task, short-pick or reversal record |
| `packing.started`, `carton.created`, `carton.packed`, `carton.closed`, `carton.reopened` | Session, carton or content record |
| `label.generated`, `carton.staged`, `wave.execution.progressed` | Print history, staged carton or fulfillment evidence |

The [bounded SQL templates](execution-diagnostics.sql) explain missing pick work, stalled dependencies, replenishment backlog, invalid reservations, shorts, pick and pack mismatches, invalid carton content, closure failures, missing internal labels or staging confirmations, inconsistent fulfillment counters and missing outbox evidence. Follow the reference ID and correlation to protected audit and inventory history. The API returns fixed findings within the caller’s scope. Future Copilot can link to that evidence.
