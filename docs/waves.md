# Wave planning and allocation

Phase 9 turns selected outbound demand into warehouse-scoped allocation plans and, after confirmation, inventory reservations and initial pick tasks. V28 adds the wave domain, V29 enables controlled execution commitments, and V30 adds the diagnostic projection. The physical inventory ledger and reservation lifecycle continue to belong to Inventory.

## Data dictionary

All business records carry a tenant and warehouse scope. IDs and revisions are stable references. Quantities use exact base units with up to six fractional digits.

| Relations | Purpose and important fields |
| --- | --- |
| `wave.wave_header`, `wave.wave_order`, `wave.wave_demand` | Header code, state, version, scope, pinned settings and active plan. Membership relates accepted outbound orders and their lines to the wave. Demand records retain the selected base quantity and active flag. |
| `wave.wave_template`, `wave.wave_selection_rule` | Versioned strategy and policy references, maximum orders, lines, base units, grams and cubic millimeters, and order header and warehouse-local date filters. |
| `wave.allocation_strategy`, `wave.allocation_rule`, `wave.pick_location` | Revisioned position ordering, picking preferences, zone exclusions and priority, and storage-location pick-face eligibility and ranking. |
| `wave.release_policy` | Revisioned partial release, shortage disposition, required pick face, reservation lifetime, released cancellation and configured backorder reason. |
| `wave.wave_plan`, `wave.plan_detail` | Immutable plans, numbered per wave. The plan records local date, selected configuration revisions, outbound policy revision, exact calculation digest, workload, quantities and status. Details record the corresponding demand and outbound header, line and fulfillment versions. |
| `wave.allocation_request`, `wave.allocation_candidate` | Allocation inputs for a plan detail and ranked evidence for each observed balance. Candidates retain the balance version, available quantity before the plan, selected quantity, location, LPN, lot, pick method and acceptance or rejection code. |
| `wave.shortage`, `wave.replenishment_requirement` | Unallocated requested base units, disposition and cause. When qualified reserve stock can cover a pick-face shortage, a proposal records the supported quantity and its plan and shortage references. |
| `wave.wave_release`, `wave.release_attempt` | Confirmed release and selected plan, request key, state and correlation. Attempts record success or failure evidence. |
| `wave.order_commitment`, `wave.allocation_result`, `wave.release_backorder` | Exclusive active wave per order, tied to an outbound release request. Selected candidates become committed allocation quantities with one inventory reservation per result. The backorder link tracks any residual order demand disposition created by the release. |
| `wave.pick_detail`, `task.work_task` | Initial work, priority and status with wave, allocation, order, line, item, source location, LPN, lot, quantity, UOM and method. READY rows have no prerequisite work. A projection reports RESERVATION_UNAVAILABLE when the reservation is unusable. |
| `wave.wave_history`, `wave.wave_exception` | Append-only state and action evidence, revision, actor, time, correlation and diagnostic codes. |
| `wave.diagnostic_finding` | Read-only operational evidence linking findings to waves, plans, business references, policy revisions and correlation IDs. |

The wave detail, workload and monitoring queries project the active immutable plan, current membership, ready task count and reservation alerts. Initial picking classifications are EACH, CASE and PALLET. Phase 10 executes these tasks through RF scans and supports ordered list, batch and zone groupings. Its [execution monitor](execution.md#task-and-inventory-invariants) derives progress from pick, carton and staging confirmations. Pick-to-light remains deferred.

## Selection, policy and planning

Draft membership is advisory. The same order or line can appear in several drafts so a planner can compare options. An active release claims the whole order for one wave, including when the release quantity is partial. The database prevents a second active order commitment. Future demand can be replanned after the commitment is safely closed.

Manual selection accepts complete orders or explicit line IDs with base quantities. Template selection applies header filters, the date window and capacity limits in order-priority order. Membership, planning and release reuse outbound validation for holds, open demand, date and route requirements, live item configuration and commitments. Order, line and unit ceilings are inclusive. Weight and volume limits use verified active EACH master dimensions and reject demand if required measurements are missing. The order picker shows cached outbound eligibility where available and labels unevaluated orders. The plan recomputes current demand and availability.

The outbound warehouse policy supplies the authoritative local time zone, planning date, route and late-ship rules, and applicable outbound restrictions. A selected template pins its allocation strategy and release policy. For a manual wave the operator selects these explicitly. Wave restrictions further narrow the eligible set. Both policy levels must allow partial release, and a wave backorder requires outbound permission and an active configured reason. A newer revision of any pinned configuration requires refreshing the wave setup and replanning. A stale stock snapshot requires a fresh plan. The release uses the selected immutable revision and recomputes its digest under the warehouse lock.

| Rule | Allocation behavior |
| --- | --- |
| Shared supply | All wave lines share one budget per inventory position. Line order is priority, requested ship date, order ID and line ID. Selected quantities and attributed reserve coverage each spend from this budget. |
| Ranking | Zone rule priority comes first, followed by configured pick-face, consolidation and packaging preferences. FEFO uses expiry then receipt time. FIFO uses receipt time. LOCATION uses configured location priority. Position ID breaks remaining ties. |
| Eligibility | The shared Inventory position projection accounts for reservations, holds, status, storage eligibility, count locks and active item configuration. The allocator additionally checks strategy exclusions, lot restrictions and expiry against the later of local planning date and requested ship date, plus minimum shelf life. |
| Packaging | An allowed whole-pallet pick requires a qualifying pallet LPN with one positive position and compatible pack size. CASE uses configured full case multiples. Mixed assignments can fall back to EACH where permitted. Serial-controlled eaches require whole units. |
| Conservation | Per line, selected demand equals planned allocation plus shortage. Per position, selected quantities never exceed its allocatable balance. Replenishment evidence is bounded by the shortage and available reserve budget. Committed allocation sums must equal the changes to protected outbound allocated quantities. |

Planning and replanning preserve stock and create no reservations. A strict or empty allocation records PLAN_FAILED and the associated shortages. Partial LEAVE_OPEN keeps residual demand available subject to the active commitment. Partial BACKORDER records a managed outbound backorder at release. Replenishment proposals are evidence for future work. A fresh plan after actual stock movement into an eligible pick face can create picks.

## Lifecycle and release

`DRAFT → PLANNING → PLANNED | PLAN_FAILED`. Membership and configuration edits reset the active plan and return to DRAFT. `HELD` suspends draft or planned work. Resume restores its prior state. `PLANNED → RELEASING → RELEASED`. Planning and release transitions occur inside their transactions, so readers primarily see their final states. Controlled release failures may record RELEASE_FAILED, an exception and a failure event in a separate transaction after rollback. Conditional retries require a fresh plan when evidence changes.

Release requires `wave.release`, the current wave revision in `If-Match`, a selected `planVersion`, confirmation and an `Idempotency-Key`. The same key and payload replay the original saved response. Reusing a key for a different payload conflicts. The command revalidates eligibility, versions and position evidence, sets a fresh expiry and atomically commits central Inventory reservations, allocations, outbound requests and counters, pick tasks, history, audit and outbox. The runtime role cannot write protected execution counters directly. A scoped database function verifies the wave transition, exact plan results, linked reservations and task evidence before applying the counter delta.

Cancellation before release retires the wave and its plan selection. Released cancellation requires the pinned policy to permit it and verifies that every linked task is unstarted and that no fulfillment activity or backorder change prevents reversal. It cancels eligible tasks, releases outstanding reservations and reverses commitments and their counter deltas in one transaction. Completed physical work uses future controlled reversals. Both release and cancellation leave on-hand stock and its physical movement ledger intact.

The warehouse operating row is the shared serialization point for wave and stock mutations. The transaction takes this lock before reading current revisions and writing inventory, demand or tasks. Future lock-granularity changes must preserve a consistent order and be benchmarked against representative workloads.

## REST and navigation

Use the secured prefix `/api/v1/waves/tenants/{tenant}/warehouses/{warehouse}`. `GET /api/v1/waves/warehouses` lists authorized warehouses. Scoped lists use the standard `page`, `size`, `q`, `status` and resource-specific `waveId`, `planId` or `parent` filters. Collections use deterministic resource ordering. Exact decimals and IDs are strings in API output. Unauthorized scope and stale revisions follow the standard API errors.

| Operation | Route under the scoped prefix | Permission |
| --- | --- | --- |
| Select and summarize | `GET /eligible-orders`, `GET /order-lines`, `POST /selection-summary` | `wave.read` |
| Configure | `PUT /strategies`, `/policies`, `/templates`, `/pick-locations/{id}` | `wave.template` |
| Create and edit | `POST /waves`, `PUT /waves/{id}`, `POST /waves/{id}/demand`, `DELETE /waves/{id}/demand/{demand}` | `wave.create` |
| Plan and replan | `POST /waves/{id}/plan` | `wave.plan` |
| Hold and resume | `POST /waves/{id}/hold`, `POST /waves/{id}/resume` | `wave.hold` |
| Release | `POST /waves/{id}/release` | `wave.release` |
| Cancel | `POST /waves/{id}/cancel` | `wave.cancel` |
| Read plan, setup and execution evidence | `GET /{resource}` and `GET /{resource}/{id}` for `dashboard`, `waves`, `members`, `demand`, `demand-summary`, `templates`, `selection-rules`, `strategies`, `allocation-rules`, `policies`, `pick-locations`, `plans`, `plan-details`, `candidates`, `shortages`, `replenishment`, `allocations`, `releases`, `release-attempts`, `tasks`, `exceptions` and `history` | `wave.read` |
| Diagnostics | `GET /diagnostics`, `GET /diagnostics/{id}` | `wave.diagnostics` |

Setting changes use `If-Match` with the current revision, starting at `"0"`. Existing wave commands need the current wave version. Create, release and cancel require idempotency keys. Create accepts a manual `selection` of `orderIds` and `lines` (line ID and base-unit quantity), or `templateId` with `autoSelect: true`.

Navigation ID `OUTBOUND_WAVE_PLANNER` opens `/outbound/waves/planner?tenant={tenant}&warehouse={warehouse}`. Planner filters are `q`, `orderType`, `route`, `destination`, `eventCode`, `priority`, `requestedShipDate`, `lateShipDate`, `eligibility` and `page`. Eligibility accepts ELIGIBLE, BLOCKED or UNEVALUATED. Deep-link to a wave via `/outbound/waves/waves?tenant={tenant}&warehouse={warehouse}&record={waveId}`. Plan and operational screens support `waveId` and where applicable `planId`. The dashboard, templates, wave details, plans and candidates, committed allocations, shortages, replenishment, release, monitor, exceptions and history use these live APIs.

## Events and diagnostics

Events use the existing outbox with aggregate type `wave`. Every payload has schema version 1, wave ID, code, revision and state. The envelope provides tenant, warehouse, timestamp and correlation. Consumers deduplicate by outbox record ID.

| Event | Additional payload |
| --- | --- |
| `wave.created`, `wave.held`, `wave.resumed` | Core wave state and revision |
| `wave.planned`, `wave.replanned` | Plan ID and version, quantities and releasable indicator. Read the plan for its outbound policy revision. |
| `wave.released` | Release ID, plan ID and version, allocated quantity, task count and reservation expiry |
| `wave.release.failed` | Attempt ID, plan version and failure reason |
| `wave.cancelled` | Release ID when present and cancellation reason |
| `allocation.committed` | Release, allocation, order, line and reservation IDs, quantity |
| `allocation.shortage.detected` | Plan, shortage and line IDs, short quantity and cause |
| `replenishment.required` | Plan and requirement IDs, supported reserve quantity |
| `pick.task.created` | Task, allocation and reservation IDs, picking method and quantity |

The [bounded read-only SQL](wave-diagnostics.sql) and scoped API cover planning failures, stale plans, missing membership, unavailable physical stock, shortages, invalid candidates, missing or orphaned reservations, duplicate commitments, missing tasks or release events, fulfillment discrepancies and replenishment requirements. Diagnostic rows carry business references and policy revisions. Follow the correlation ID to the corresponding audit and outbox evidence. The SQL is for a trusted support operator with known tenant and warehouse IDs. The application exposes fixed queries through IAM and provides stable navigation for future incident tools. Kafka delivery and AI-generated recommendations remain deferred.
