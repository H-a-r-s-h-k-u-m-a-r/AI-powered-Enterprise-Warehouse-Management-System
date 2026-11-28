# Inbound receiving and directed putaway

The inbound module uses the local Spring Boot profile, Keycloak, and PostgreSQL. It reuses active supplier, item, item-warehouse, UOM, barcode, storage-rule, facility and reason-code records. Configure an operating location before using it for a scheduled dock, receipt, or putaway. The [development ledger](../DEVELOPMENT_STATUS.md) contains the verification results.

## Operating setup

1. Create a warehouse, zone, and locations in Catalog. Create an active supplier and item in Master Data and assign the item to the warehouse. Define alternate UOMs, barcodes, shelf life, dimensions, and handling requirements when applicable.
2. In **Inbound → Operating Locations**, configure the facility locations as DOCK, RECEIVING, or STORAGE. Supply a unit capacity for each storage location and optional weight, volume, temperature, and hazardous-material settings.
3. Save a versioned **Receiving Policy**. Choose under-receipt behavior, the over-receipt ceiling, ASN and inspection requirements, lot and serial rules, shelf-life minimum, item and lot mixing, and the default putaway order and priority.
4. Use Purchase Orders and ASN Management for planning. Use Dock Appointments and Inbound Shipments to schedule a dock and record arrival. Receiving Workbench can open a PO or ASN receipt and requires a staging location.
5. Use the RF receive form for the SKU or barcode, units, LPN, and tracking data. Inspect quarantined inventory before directing it to storage. Plan putaway, claim or start the task, then scan the LPN and destination to confirm movement.

The authenticated workspace also provides Expected Receipts, Receiving Exceptions, Inventory Balances, Inventory Transactions, and the deterministic Inbound Planner. Search, status filters, and pagination are server-side. Forms use live warehouse-scoped lookup records.

## Data dictionary

Business tables use surrogate IDs and carry tenant and warehouse identifiers. Composite foreign keys enforce the scope of parents. The operating warehouse anchor ties that pair to the existing company and facility. Mutable records carry a numeric revision. Audit and event rows carry actor and correlation information where applicable. Timestamps use timestamptz. Quantities use exact numeric values with six fractional base-unit digits.

| Schema and table | Business meaning and key columns |
| --- | --- |
| config.operating_warehouse | Warehouse and tenant ownership with the company key. This is the row used to serialize operational writes in the warehouse. |
| config.receiving_policy | Append-only policy revisions with tolerance, ASN, inspection, lot, serial, expiry, mixing, priority and ordering settings. |
| config.location_profile | Facility location, current type and status, unit/weight/volume capacity, temperature in Celsius, hazmat eligibility, and priority. |
| inbound.purchase_order | PO code, external ID, supplier, expected delivery date, optional tolerance, and state. |
| inbound.purchase_order_line | Item, line number, ordered UOM and quantity, conversion snapshot, and ordered and received base quantities. |
| inbound.purchase_order_schedule | Dates and quantities in the line's ordered UOM. Scheduled quantities cannot exceed the order line. |
| inbound.asn | PO reference, ASN external ID, shipment reference, expected date, and state. Multiple ASNs may share a PO. |
| inbound.asn_line | PO line and item, ASN UOM and conversion, expected and received base quantities, and optional carton or pallet. |
| inbound.asn_carton, inbound.asn_pallet | Unique container codes within an ASN. A carton can belong to a pallet. |
| inbound.dock_appointment | Dock, trailer, time interval, arrival time and state. The scheduling transaction rejects overlapping active time windows for a dock or trailer. |
| inbound.inbound_shipment | Shipment code, optional ASN and appointment, trailer, dock and arrival state. The database enforces one arrived shipment per dock and trailer. |
| inbound.receipt | PO, optional ASN and arrived shipment, staging location, policy revision, receipt code and state. |
| inbound.receipt_line, inbound.receipt_lpn | Accepted scan, PO/ASN line, quantity, UOM, disposition, balance, and the receipt's scoped inventory LPN. |
| inbound.receipt_exception | Under-receipt, tolerated over-receipt, damage or failed inspection. Resolution notes and optional receiving reason code are recorded and audited. |
| inbound.receipt_confirmation, inbound.receipt_status_history | Immutable confirmation and recorded receipt state transitions. |
| inventory.inventory_lpn, inventory.lpn_detail | Warehouse-unique receiving labels, packaging kind, and immutable intake details by item, lot and accepted quantity. |
| inventory.inventory_lot, inventory.inventory_serial | Lot code and expiry unique per warehouse/item; serial identity unique by tenant/item. |
| inventory.inventory_balance | Current physical location, exact quantity, and disposition of an intake detail. The detail supplies item, lot and LPN. |
| inventory.inventory_transaction | Immutable RECEIVE, MOVE or RESTATUS record with the amount, previous/new location or status, actor and correlation ID. |
| inventory.inventory_hold | One active hold per balance, with reason and release timestamp. |
| quality.inspection_request, quality.inspection_result | Quarantined balance and source receipt line, inspection state and immutable pass/fail result. |
| putaway.putaway_strategy, putaway.putaway_rule | Active warehouse strategy with ordering and optional prioritized zone rules. A new strategy replaces an inactive strategy while preserving its history. |
| putaway.putaway_request, putaway.putaway_candidate | Plan for one balance and candidate decisions by attempt, including the first failed rule for each location. |
| putaway.putaway_assignment | Task, balance, source, destination, exact units and optional weight and volume reserved until released. |
| putaway.putaway_confirmation, putaway.putaway_exception | Scan-confirmed move and capacity or execution exceptions. |
| task.work_task, task.task_status_history | Putaway task priority, assigned actor, status and state changes. |
| event.outbox_event | Append-only event type, aggregate ID, scope, correlation, UTC time and JSON payload. |
| event.operation_key | Scoped operation, idempotency key, request fingerprint, and original response. |
| inbound.diagnostic_fact | Read-only warehouse-scoped relational facts used for operational diagnostics. |

## Invariants and policy precedence

- Receipt creation pins the current receiving-policy revision. The tighter warehouse and PO tolerance limits both PO and ASN receipt quantities. Under-receipt completion either blocks or writes an exception and leaves the outstanding order or ASN open.
- Item and warehouse lot or serial requirements combine. An expiry-controlled item needs an expiry date, the date must satisfy the pinned UTC min-days policy and item shelf life, and serial-tracked stock needs one unique serial per base unit. UOM conversion must fit exact base precision.
- An accepted scan atomically writes stock, history, the audit trail and outbox events. Same-key identical retries return the stored first response; a different payload with that key returns 409. Independent competing scans are serialized on the warehouse row. The database allows only one RECEIVE transaction per balance.
- Physical on-hand includes AVAILABLE, QUARANTINE and BLOCKED rows. Allocation eligibility requires AVAILABLE status, an active storage profile, active item and warehouse assignment, no hold, and an unexpired lot. A pass releases a quarantine hold and leaves the balance in staging until it is put away. Failed inspections and damaged stock remain blocked.
- Putaway applies the current receiving-policy mixing rules and the active strategy. With no explicit strategy, it uses the policy order and location priority. A strategy's active zone rules restrict eligible zones and override location priority. Item storage restrictions, temperature and hazmat controls, existing stock and active reservations must satisfy the destination profile. Weight and volume use active EACH dimensions and reject candidates with missing measurements when a matching limit is configured.
- Planning reserves capacity in the same transaction that creates the task. Confirmation revalidates scans, source balance, current compatibility and available capacity, then moves the entire balance and completes the task atomically. Cancellation or exception releases the reservation and reopens the request. Same-item lot mixing follows policy, and a putaway move never increases warehouse on-hand.
- The warehouse row lock keeps write ordering simple for the local modular monolith. Site-level throughput and more granular locking require performance verification before high-volume deployment. [PostgreSQL row locking](https://www.postgresql.org/docs/18/explicit-locking.html)

### State transitions

| Record | Transitions |
| --- | --- |
| Purchase order and ASN | OPEN to PARTIAL or RECEIVED according to cumulative quantities. OPEN can cancel before linked active dependencies or receipts exist. |
| Dock appointment | SCHEDULED to ARRIVED to COMPLETED by the linked shipment. SCHEDULED can cancel when it has no open shipment. |
| Shipment | EXPECTED to ARRIVED to COMPLETED. EXPECTED can cancel. Arrived shipments stay at their dock until open receipts are completed. |
| Receipt | OPEN to PARTIAL after its first scan, PARTIAL to COMPLETED on confirmation. Closing requires at least one accepted scan. |
| Inspection | OPEN to PASSED or FAILED. The result is immutable. |
| Putaway request and task | Request OPEN or NO_LOCATION to ASSIGNED to COMPLETED. An assigned task can start, then confirm. Cancellation or exception reopens the request for planning. |

## REST routes and permissions

Use a Keycloak bearer token. The base path is /api/v1/inbound/tenants/{tenant}/warehouses/{warehouse}. GET /api/v1/inbound/warehouses lists the caller's inbound warehouse choices. Collection reads accept page, size, q and status when a status filter applies. Page numbers start at zero, sizes are 1–100, and revisions and bigint IDs are returned as strings. Quantities are returned as decimal strings.

| Route under the base path | Method and authority |
| --- | --- |
| /purchase-orders, /purchase-order-lines, /delivery-schedules, /expected-receipts | GET with inbound.read. POST /purchase-orders, PUT /purchase-orders/{id}, POST /purchase-orders/{id}/cancel, and POST /purchase-orders/import use inbound.write. |
| /asns, /asn-lines, /asn-cartons, /asn-pallets | GET with inbound.read. POST /asns, /asns/import and /asns/{id}/cancel use inbound.write. |
| /appointments, /shipments | GET with inbound.read. POST creates a record with inbound.write. POST appointment cancel or shipment arrive, complete and cancel changes its state. |
| /policy, /policy-revisions, /location-profiles | GET with inbound.read. PUT /policy and PUT /location-profiles/{locationId} use inbound.policy.write. The first write uses If-Match "0". |
| /receipts, /receipt-lines, /receipt-exceptions | GET with inbound.read. POST /receipts opens a receipt. POST /receipts/{id}/scan or /complete and POST /receipt-exceptions/{id}/resolve use receiving.execute. |
| /inspections, /inspection-results | GET with quality.read. POST /inspections/{id}/resolve uses quality.execute. |
| /inventory-balances, /inventory-transactions | GET with inventory.read. History is append-only. |
| /putaway-requests, /putaway-tasks, /putaway-candidates, /putaway-exceptions, /putaway-strategies, /putaway-rules | GET with putaway.read. POST /putaway-requests creates a plan and POST /putaway-tasks/{id}/{action} assigns, starts, confirms, cancels, or records an exception using putaway.execute. POST strategy creation or deactivation uses inbound.policy.write. |
| /suppliers, /items, /locations, /zones | GET scoped picklists with inbound.read. Item choices are active warehouse assignments. |
| /diagnostics | GET with inbound.read. Putaway findings additionally require putaway.read. Quarantine requires quality.read or inventory.read. |

Use the quoted revision in If-Match for changes and state transitions. Expect 428 if missing and 412 if stale. Imports and receipt scans require Idempotency-Key. Imports require an external ID and store the complete original response. Conflicts also include blocked transitions, scope-valid duplicate identities, and capacity or tolerance failures. A putaway plan can return NO_LOCATION with persisted diagnostics.

Example scan body for POST /receipts/{id}/scan. The optional asnLineId and containerCode apply to ASN receipts.

~~~json
{
  "poLineId": "42",
  "scan": "SKU-101",
  "uom": "EA",
  "quantity": "1",
  "lpnKind": "CARTON",
  "lpnCode": "LPN-101",
  "lot": "LOT-26",
  "expiry": "2027-10-01",
  "serials": ["SERIAL-1"],
  "damaged": false
}
~~~

## Durable event contract

Consumers can identify an event by outbox ID and use tenant, warehouse, aggregate type, aggregate ID, correlation and UTC creation time as the envelope. Payload keys use snake_case. Bigint values and exact decimals are strings. Events are committed with their business changes. The Integrator delivers subscribed `receipt.completed` events with stable event IDs for receiver deduplication. See the [outbox contract](operations.md#outbox).

| Event type | Aggregate and payload |
| --- | --- |
| purchase_order.created | purchase_order header, including code, supplier_id, external_id, expected_date and status |
| asn.created | asn header, including purchase_order_id, code, external_id, shipment_reference and expected_date |
| inbound_shipment.arrived | inbound_shipment after arrival, including appointment_id, asn_id, dock_location_id, trailer_reference and arrived_at |
| receipt.line.received | receipt_line, including receipt_id, PO/ASN line, item, balance_id, input_quantity, base_quantity and disposition |
| receipt.completed | receipt confirmation with receipt_id, actor_id and correlation_id |
| inventory.changed | inventory_transaction with action, balance_id, quantity, from/to location and from/to status |
| quality.inspection.completed | inspection_request outcome, result_id and balance_id |
| putaway.task.created | work_task envelope with assignment, task_id, balance_id, source, destination, quantity and reserved measures |
| putaway.completed | putaway_assignment and confirmed balance, source, destination and quantity |

## Deterministic diagnostics

The planner exposes stable finding codes and observed evidence. For idle receipts use idleMinutes (1–43200, default 120). This window is part of the observation query.

| Finding | Deterministic evidence |
| --- | --- |
| MISSING_ASN_RECEIPT | Open ASN is past its expected UTC date and has no received line. |
| RECEIVING_QUANTITY_DISCREPANCY | An unresolved under- or over-receipt exception. |
| STUCK_RECEIVING | Last scan time or receipt creation predates the requested idle window. |
| MISSING_PUTAWAY_TASK | AVAILABLE balance in receiving has no active reservation. |
| NO_ELIGIBLE_LOCATION | Latest request remains NO_LOCATION. Inspect the recorded reasons in Putaway Candidates. |
| QUARANTINED_INVENTORY | Current balance has a pending quality decision. |
| MISSING_RECEIPT_CONFIRMATION | Completed receipt is missing its confirmation row or durable event. |

To investigate the current scope, query the same diagnostic view using bound tenant and warehouse parameters.

~~~sql
SELECT kind, entity_type, reference, detail, observed_at
FROM inbound.diagnostic_fact
WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
  AND (kind <> 'STUCK_RECEIVING' OR observed_at < now() - (:idle_minutes * interval '1 minute'))
ORDER BY observed_at DESC, kind, id DESC;
~~~

Use the protected API for operator access. The SQL is a developer reference for the future read-only diagnostic service. Findings describe observed states and rule outcomes. Predictive Copilot, Kafka delivery, cycle counts, stock adjustments and outbound allocation execution remain future work.
