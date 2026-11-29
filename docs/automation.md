# Warehouse Automation Gateway

WarehouseOS HTTP Simulator V1 is a local, vendor-independent protocol. A Spring Boot gateway persists delivery and evidence on PostgreSQL. The React Automation Console uses the same APIs as signed simulator clients, with a separate operator permission. The application opens no outbound automation sockets. The current adapter uses loopback HTTP, which already provides framing and UTF-8 JSON, bounded payloads and signed identities for local verification.

Production commissioning requires authorized vendor specifications and site acceptance. Phase 18 covers the WarehouseOS simulator protocol for pick-to-light, conveyor and barcode scanning, sorting, printing and generic heartbeat monitoring. Honeywell BOS, RTS, proprietary equipment protocols, PLC interlocks and physical equipment certification are outside the tested scope.

## Database and ownership

| Structure | Purpose |
| --- | --- |
| `automation.controller` | Warehouse, controller type, lifecycle state, configuration revision and optional binding to an existing signed service identity |
| `adapter_configuration` | Immutable version of protocol, heartbeat cadence, command acknowledgement deadline and queue timeout |
| `station`, `device_address` | Scoped mappings to a controller and optional warehouse zone or location. PTL requires a mapped picking source. An address is unique within its controller. |
| `routing_rule` | One scoped destination code per rule, associated with an enabled sorter address at dispatch |
| `connection_session`, `heartbeat_history` | One active authenticated session per controller and a timeline of accepted heartbeat events |
| `command`, `print_request` | Durable command with pinned configuration revision, exact business references and optimistic version. Print requests are a projection of print commands. |
| `command_attempt`, `acknowledgement`, `command_history` | Immutable handoff, acknowledgement and status history |
| `device_event`, `pick_application` | Immutable accepted or rejected event receipt and the reference to any applied pick or short-pick record |
| `exception`, `diagnostic_evidence`, `controller_dashboard` | Recorded operational observations, diagnostic linkage and current connection and command counts |

V68 creates the automation domain. V69 registers the Support Engineer category, scoped diagnostics and read-only Copilot tools. V70 registers the scheduler handler and monitoring projections. Runtime can append evidence and update only defined lifecycle fields. Command transitions and execution links use warehouse serialization shared with the existing execution domain. Audit records and outbox events are written in the same transaction as the command transition.

## Connections and message format

All routes are scoped under `/api/v1/automation/tenants/{tenant}/warehouses/{warehouse}`. Devices use the `/device/{controller}` channel with a signed Keycloak client-credentials identity bound to that controller. A signed human with `automation.simulate` can use `/simulator/{controller}`. Both paths require a loopback peer. The gateway has no configurable host or port for external equipment.

| Operation | Request |
| --- | --- |
| `POST …/connect`, `/poll`, `/disconnect` | JSON object with `session`, a fresh UUID chosen by the simulator. Reusing the current session is idempotent for its authenticated identity. |
| `POST …/events` heartbeat | `messageId` UUID, `session` UUID, and `type: "HEARTBEAT"` |
| `POST …/events` command reply | Same base fields with `commandId` and `addressId` as decimal strings and `correlationId` as the command UUID |
| `POST …/events` PTL pick | Reply fields with `type: "PICK"` and a positive decimal string `quantity`, up to six fractional digits |
| `POST …/events` carton scan | Base fields with `type: "CARTON_SCAN"`, scanner `addressId` as a decimal string and a bounded `barcode` |

Command reply types are `ACK`, `PICK`, `SHORT_PICK`, `SORTED` and `PRINT_FAILED`. The event endpoint accepts at most 8 KiB and rejects unknown members. Validate UUID, controller, address, session, correlation, current state and any quantity before accepting. Malformed events persist a fixed reason after authentication. Arbitrary JSON and parser error text are discarded. Rejected receipts return HTTP 422. An exact replay within the active session returns the original receipt. Reusing the same message ID with different material is a conflict recorded for investigation. Session keys and message fingerprints are excluded from the Console and audits.

A connection is stale after two missed configured heartbeat intervals. A stale connection can re-establish its session with a heartbeat or reconnect under a fresh UUID. Explicit disconnect closes the session immediately. Maintenance and disabled controllers refuse communication and suppress stale-heartbeat observations. Device status describes the authenticated simulator connection and supplies evidence about protocol progress.

## Command lifecycle

Queueing persists a scoped command before delivery. A poll atomically claims an eligible command and records one attempt and its acknowledgement deadline. A response lost after that transaction leaves a durable dispatch. The gateway never sends that command a second time. A timed-out queued command can be classified as `TIMED_OUT` because it has no delivery attempt. A timed-out dispatched command becomes `OUTCOME_UNKNOWN` and requires investigation. A late acknowledgement cannot activate it. An acknowledged PTL command can be cancelled before accepted pick evidence. The simulator has no physical actuator whose state needs to be reversed.

PTL activation requires a started, assigned pick with an active reservation and a station mapped to its source. The device acknowledges the operation, then submits a picked quantity or a short-pick observation. An authorized warehouse operator applies accepted evidence through the existing picking service using the expected task revision and normal location, LPN, item, lot, tote, reservation, packaging and serial checks when applicable. Partial picks consume their precise reservation remainder and produce a regular picking confirmation. A separate activation can display the remaining assignment. Replay returns the persisted application receipt.

Conveyor scans resolve an existing carton from its LPN or internal label. Routing uses the planned shipment destination with the assigned staging location as a fallback. An enabled sorter mapping must exist for that destination. Duplicate scans find the existing route command, including when they arrive with fresh message IDs. Sorting records simulator evidence. Shipping remains an explicit workflow.

Printing references an internally generated label. An ACK records acceptance by the simulator. A reviewed reprint can be queued after an explicit simulator failure or expiry before dispatch. Each attempt has a separate identifier. Each original label allows two reviewed reprints. Ambiguous deliveries are escalated without reprint. Physical output and label quality require separate evidence.

## Console and operations

Use `/automation` with the standard `tenant` and `warehouse` URL parameters. `AUTOMATION_CONSOLE` and `AUTOMATION_EXCEPTIONS` are the registered Copilot navigation IDs. PTL detail links use `/automation/operator?tenant=…&warehouse=…&record=…`.

- Registry through `POST /controllers`, `PUT /controllers/{id}`, `POST /stations`, `PUT /stations/{id}/status`, `POST /addresses` and `POST /routes`. Revisions use `If-Match`.
- Queue with `POST /ptl` or `POST /prints` and a scoped `Idempotency-Key`. PTL also requires the current task revision. Use `GET /ptl/{id}` to read the assignment and `POST /events/{id}/apply-pick` to apply recorded evidence.
- Read controllers, configurations, stations, addresses, routes, sessions, heartbeats, commands, attempts, events, acknowledgements, history, exceptions and prints through scoped collection resources with the `after` cursor. The server returns at most 100 records. The warehouse picker uses the permission-filtered `GET /api/v1/automation/warehouses` endpoint.
- Run `POST /diagnostics/sweep` manually or schedule `AUTOMATION_MONITOR` in Console with an explicitly scoped service grant for `automation.monitor`. The scheduled request uses signed loopback HTTP and the registered job handler. Polling and receiving also examine expired work for that controller.
- Use the browser simulator to acknowledge, withhold or delay an acknowledgement, send a partial confirmation, replay an event, report a failure, disconnect or send a heartbeat. The signed workflow and contract tests generate invalid and reordered messages directly.

Permissions distinguish `automation.read`, `automation.manage`, `automation.dispatch`, `automation.simulate`, `automation.device`, `automation.review`, `automation.diagnose` and `automation.monitor`. Applying PTL evidence also requires `execution.pick`, task ownership and a current valid reservation.

## Diagnosing incidents

Use SQL Workbench approved templates against the `diagnostics.automation_findings`, `diagnostics.automation_controllers` and `diagnostics.automation_commands` projections. They apply the active diagnostic warehouse lease and a separate read-only database role. These queries use bound filters.

```sql
SELECT id, code, command_status, lease_until, acknowledgement_id, correlation_id
FROM diagnostics.automation_findings
WHERE code = :code
LIMIT 20;

SELECT id, code, connection_status, last_heartbeat_at, pending_count, failed_count
FROM diagnostics.automation_controllers
WHERE connection_status = :state
LIMIT 20;
```

Use `MISSING_ACK`, `STALE_HEARTBEAT`, `INVALID_DESTINATION`, or `PRINT_FAILED` as the first query’s `code`. Review the attempts and event receipts tied to the correlation ID. A Support Engineer incident can reference `AUTOMATION_FINDING` so the investigation links the stored evidence. Copilot uses registered read-only tools. Gemini receives bounded evidence classifications and can only return fixed hypotheses referring to supplied IDs. A device-control request has no registered command or recovery tool.

## Verification

Local acceptance on 2026-11-29 IST passed 89 Java tests with live Keycloak and isolated PostgreSQL 18.4, 121 Python tests, the frontend production build and eight authenticated Edge scenarios. The seeded V2–V70 upgrade preserved its catalog. The warehouse fixture checked physical stock and reservation invariants across PTL picking, simulated sorting and printing. A restarted gateway recovered a pending print with one delivery attempt. Tests also executed all 31 Workbench templates and verified scoped access, duplicate handling, deadline evidence and Copilot refusal of device control.

The authorized Gemini sandbox used `gemini-3.1-flash-lite` to assess four synthetic findings with evidence-linked, qualified conclusions. Successful assessments took 856–1,849 ms. The missing-acknowledgement finding succeeded after one reviewed timeout retry. Hardware protocol certification and throughput benchmarking remain separate work. [Development status and per-scenario results](../DEVELOPMENT_STATUS.md)
