# Enterprise Console and Integrator

WarehouseOS keeps schedules, execution ownership, operator decisions and transport evidence in PostgreSQL. Existing domain APIs still own receipts, orders, inventory and shipment confirmation.

## Scheduler

Quartz JDBC JobStore provides durable triggers, misfire handling and an optional clustered store. Phase 12 uses Spring scheduling as a lightweight wake-up and PostgreSQL as the sole persistent queue for work, dependencies, operator history and leases. Single-node local execution is the supported topology. Distributed recovery and throughput remain unverified. [Quartz JDBC JobStore](https://www.quartz-scheduler.org/documentation/quartz-2.5.x/configuration/ConfigJobStoreTX.html)

Start the backend with the existing local profile and `WAREHOUSE_OPERATIONS_WORKER_ENABLED=true`. Register the configured `WAREHOUSE_OPERATIONS_HOST_CODE` in each participating warehouse. It defaults to `LOCAL`. Register only the installed handlers intended for that warehouse. The poller uses one execution thread. A host with no heartbeat is offline. An enabled host without a heartbeat for 30 seconds is stale.

Schedules support six-field cron, a fixed-second interval anchored to the first occurrence, or a one-time instant. Cron uses the warehouse IANA zone. A local time in a DST gap has no occurrence. Overlap behavior follows successive instants from Spring cron. Within grace, the scheduler queues a due occurrence. Beyond grace, SKIP records a misfire and FIRE_ONCE queues one catch-up. The schedule cursor and unique occurrence commit together.

Disabling stops future occurrences. Holding also pauses claims of queued work. The latest prerequisite execution must succeed, and cycle checks serialize per warehouse. Active maintenance excludes matching warehouse or group claims. A queued cancellation is terminal. Running cancellation requests interruption and retains the claim until the handler exits. A handler that finishes after the request records its actual result. A timeout requests interruption. A lost process leaves a stale lease and a retained attempt. Retry preserves the execution ID and history. A stale token cannot finish a newer claim.

| Installed handler | Operation |
| --- | --- |
| `HEALTH_CHECK` | Samples application readiness, database connectivity, scheduling, host heartbeat, integration queues, intake and delivery freshness, PostgreSQL index catalog validity, CPU, JVM heap and disk. Missing measurements are UNKNOWN. |
| `INBOUND_PROCESS`, `MESSAGE_RETRY` | Processes a bounded batch of incoming or retryable messages through normal business APIs. |
| `RECONCILIATION` | Processes inventory snapshots through the existing reconciliation API. |
| `OUTBOX_DELIVERY` | Claims and delivers subscribed events to approved receivers. |
| `ELIGIBILITY_REFRESH` | Refreshes the oldest previews for open outbound demand through Outbound. |
| `RESERVATION_EXPIRY` | Runs the ordinary-reservation expiry transition with its current revision. Wave commitments retain their existing ownership. |
| `OPERATIONAL_RETENTION` | Archives up to 200 eligible operational log rows per run. Supply `{"days":90}` or another value from 30 to 3650. Audit, inventory and event history stay immutable. |

All other handlers accept `{}`. Job parameters select no executable code or commands.

## Integration and authorization

Create confidential Keycloak clients and service accounts with the WarehouseOS API audience in the approved realm. A global IAM administrator binds a service subject and client ID through Integrator registration. Each ingress client receives the `INTEGRATION_SOURCE` role in its warehouse. An inbound interface accepts messages only from its system's bound service subject and authorized party. Disable or revoke the identity through IAM.

Set `WAREHOUSE_OPERATIONS_CLIENT_ID` and `WAREHOUSE_OPERATIONS_CLIENT_SECRET` in the backend process environment for a separate processor. Give it only the required warehouse business permissions. The processor obtains a real client-credentials token and calls fixed loopback business APIs. Item creation uses the existing tenant-wide master permission. Keep secret values out of configuration records and Git.

Inbound supports REST JSON, authenticated JSON webhooks and one-record CSV. Payloads are UTF-8 and limited to 512 KiB. CSV uses one header and one data row. Encode nested arrays or objects as quoted JSON cells. A versioned mapping renames top-level fields. The destination API performs domain validation. Supported types are item master, purchase order, ASN, outbound order, order cancellation and inventory snapshot. Outbound order sources use the existing RMS, OMS and ERP vocabulary. Cancellation supplies the current revision as `version`.

Message identity combines warehouse, system and external ID. Identical bytes at the same interface revision return the existing record. Conflicting payloads return 409 and retain duplicate evidence. The original is immutable and accessible through a masked projection. Validation and attempt history retain error codes and business or correlation references. After a successful inbound command, replay records the operator's disposition and preserves the processed result. An unsuccessful replay queues the pinned original.

## Outbox

The existing `event.outbox_event` remains the source event ledger. Subscriptions cover `receipt.completed`, `inventory.adjusted`, `inventory.reconciliation.completed`, `order.partially.shipped`, `order.shipped`, `shipment.confirmed` and `trailer.dispatched`. Discovery checks delivery membership for each event. A checkpoint does not skip a late-committed lower event ID.

Set `WAREHOUSE_ENDPOINT_<REFERENCE>` in the backend process environment to the approved literal loopback HTTP URI. Store only the reference on an endpoint. For receiver authentication, supply a separate `WAREHOUSE_ENDPOINT_SECRET_<REFERENCE>` value and record its reference. HTTP blocks redirects and configuration-supplied DNS names, URL user info, arbitrary file paths and the application's own API port. Response bytes and elapsed request time are bounded. Interface protocol metadata reserves SFTP, SOAP and EDI for future adapters. SFTP execution and live RMS, OMS, ERP and TMS connectivity remain unverified.

The receiver uses the stable event ID from `X-WarehouseOS-Event-ID` and the matching `Idempotency-Key` for at-least-once deduplication. A delivery under HTTP_OK records DELIVERED after a 2xx response. EVENT_ID additionally requires the matching `X-WarehouseOS-Acknowledgement` and records ACKNOWLEDGED. Retryable errors use bounded exponential backoff with jitter. Exhausted attempts go to dead letter. Replay resends the same event ID and retains previous attempts. Response evidence contains status and length without credential values or raw response bodies. Event delivery makes no stock posting.

## Data dictionary

All operational tables use tenant and warehouse scope. Mutable records carry a revision or optimistic version. Evidence carries observed time, business references and a correlation ID where applicable.

| Relations | Meaning |
| --- | --- |
| `scheduler.job_group`, `job_definition`, `job_schedule` | Grouping, handler and parameters, priority, timeout, grace, enable and hold flags, assigned host, schedule type, zone and next occurrence. |
| `scheduler.job_dependency`, `maintenance_window` | Prerequisite edges and scoped intervals that prevent new claims. |
| `scheduler.execution_host`, `job_execution`, `job_attempt` | Worker capabilities and heartbeat, durable execution and snapshot, active claim token and deadline, attempt and outcome history. |
| `monitoring.health_check`, `health_result` | Registered code, threshold override, measured value and unit, pass/fail/unknown and time. Index catalog validity measures catalog flags only. |
| `monitoring.alert`, `alert_history` | Deduplicated code and business reference, severity, occurrence count, owner, lifecycle and authorized reason. |
| `monitoring.operational_log`, `operational_log_archive` | Structured service and severity code, execution or message, correlation and time. Archival retains the original row. |
| `integration.external_system`, `endpoint`, `interface_definition`, `transformation` | Source binding, destination and secret references, direction, transport, type, schema version, retry and acknowledgement policy, versioned field aliases. |
| `integration.message`, `message_payload`, `message_attempt`, `message_detail` | Source ID, original fingerprint and masked projection, processing lease, status and validation or domain evidence. |
| `event.delivery_subscription`, `outbox_delivery`, `delivery_attempt`, `delivery_acknowledgement`, `delivery_checkpoint` | Event selection, delivery state and attempts, explicit acknowledgement and latest confirmed progress. |
| `integration.replay_history` | Original message or delivery, actor, reason and correlation. |
| `monitoring.operational_finding` | Fixed evidence for missed execution, leases, hosts, dependencies, validation, delivery failures, retries, health and reconciliation. |

## REST and navigation

Scopes are `/api/v1/console/tenants/{tenant}/warehouses/{warehouse}` and `/api/v1/integration/tenants/{tenant}/warehouses/{warehouse}`. Both areas expose a warehouse picker and scoped collections with `page`, `size`, `q` and applicable status, date, interface, system, correlation, service, and record filters. Conditional commands require `If-Match`. Manual operational mutations require explicit confirmation and a reason.

| Operations | Permission |
| --- | --- |
| Console jobs, schedules, groups, hosts, executions, dependencies, maintenance, alerts, attempts and logs | `console.read` |
| Define jobs, schedules, groups, dependencies, maintenance and health definitions | `console.job.manage` |
| Run, hold/resume, retry/cancel, host or alert operations | `console.job.run`, `console.job.hold`, `console.job.recover`, `console.host.manage` or `console.alert.manage` |
| Health and Console diagnostics | `console.health.read` |
| Integrator systems, interfaces, endpoint metadata, subscriptions, transaction history, attempts and outbox | `integration.read` |
| Publish mappings and interfaces or manage systems, endpoints and subscriptions | `integration.configure` |
| Bind Keycloak service account | `iam.manage` |
| `POST interfaces/{id}/receive` with `X-External-Message-ID` and `X-Payload-Schema-Version` | `integration.ingest` and bound service account |
| Masked payloads and transformed payloads, or Integrator diagnostics | `integration.payload` or `integration.diagnostics` |
| `POST inbound/{id}/replay` or `deliveries/{id}/replay` | `integration.replay`, plus `integration.dead_letter` for dead-letter recovery |

Frontend URLs use `/console/{view}` and `/integrator/{view}` with tenant and warehouse parameters. Stable navigation IDs include `CONSOLE_JOBS`, `CONSOLE_ALERTS`, `CONSOLE_LOGS`, `INTEGRATION_INBOUND`, `INTEGRATION_DELIVERIES` and `INTEGRATION_OUTBOX`. Use the [bounded read-only SQL](operations-diagnostics.sql) with a known scope and follow correlation IDs to existing audit and business records.
