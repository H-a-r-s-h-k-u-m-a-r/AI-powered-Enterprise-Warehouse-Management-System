# WarehouseOS production operations

## Database and process health

Use `GET /actuator/health` for readiness and the Console Health Check Dashboard for warehouse results. The local profile exposes instance-wide evidence at `GET /api/v1/operations/instance`. It requires the global `operations.instance.read` grant. Migration V71 grants it to the built-in platform administrator. Use the returned correlation ID to match backend log entries and any related audit trail.

The instance read reports aggregate HTTP count, error count, mean latency and rolling maximum latency from Micrometer. It reports available Hikari pool gauges, database size, table scan statistics, estimated live tuples, and session waits visible to the database runtime role. Scan counters are PostgreSQL statistics since the last reset. Session counts can understate instance-wide contention because the runtime login lacks elevated activity visibility. Replica recovery describes the connected server. Primary-side streaming health, replication lag and migration history require a separate authorized database operator login.

`GET /api/v1/operations/instance/summary` uses the same global grant and returns the aggregate fields approved for Copilot and workload sampling. It reports the observation time, correlation ID, visible lock waits, long transactions, catalog index validity, pool activity and HTTP counters. The database status indicates whether the query returned data within its bound.

Recent summaries sample at most 256 rows per operational source and identify the source, sample count and flagged count. Timed groups cover scheduler attempts, integration delivery, Support provider responses, SQL Workbench and predictive serving. Automation counts failed, timed-out and ambiguous commands. Copilot counts provider-prefixed failures. A bounded group reports `TIMED_OUT` when its query exceeds the sampling deadline. Other gauges and groups can still be used. These are process and database aggregates. A sample with zero observations supplies no availability or latency conclusion.

The instance index check measures PostgreSQL catalog validity and readiness flags. PostgreSQL's `amcheck` can examine B-tree structure and verify the presence of heap tuples in the index. Keep physical checks in a DBA-approved maintenance procedure. The instance endpoint returns aggregate evidence and has no index maintenance command or raw SQL interface. [PostgreSQL 18 amcheck documentation](https://www.postgresql.org/docs/18/amcheck.html)

## Backup and restore

Run drills against PostgreSQL databases created only for verification. The repository script clones the disconnected `warehouse_os_test` database to a uniquely named source, creates a separate empty restore target, seeds a synthetic catalog and scheduler result, and measures a custom-format `pg_dump` and single-transaction `pg_restore`. It verifies the restored tenant, company, warehouse, zone, location and operating-warehouse relationships, the scoped scheduler result and its correlation ID, and successful Flyway history. It removes the two disposable databases and the temporary ACL-restricted archive when finished.

With the test applications and workers stopped, load the test connection and the cluster administrator credential into the local PowerShell process. If the cluster is already serving development, the existing PostgreSQL process stays running.

```powershell
.\database\local-postgres.ps1 -Action Start -TestDatabase
$backupDrillSecret = (Get-Content -Raw -LiteralPath '.local\postgres-dev\admin-password').Trim() | ConvertTo-SecureString
try {
    $env:WAREHOUSE_UPGRADE_ADMIN_PASSWORD = [Net.NetworkCredential]::new('', $backupDrillSecret).Password
    .\database\verify-postgres-backup.ps1 -CheckIndex
} finally {
    $backupDrillSecret.Dispose()
    Remove-Item Env:WAREHOUSE_UPGRADE_ADMIN_PASSWORD -ErrorAction SilentlyContinue
}
```

An authorized operational backup uses a separately provisioned backup identity and an approved encrypted destination with verified access controls. Review the archive inventory, record its SHA-256 and test restoration into a newly named database. Verify the migration history, catalog and representative business relationships before connecting any application. Cluster roles and grants require their own administrative recovery plan. Capture the Keycloak realm configuration and back up its identity store through an approved Keycloak procedure. Realm configuration alone does not replace identity data. Preserve encrypted credentials separately, rotate service credentials after recovery where the incident requires it, and document who can decrypt the backups. Preserve model artifacts with the matching checksum and model registry version. The local drill establishes no production recovery time or recovery point objective.

On 2026-11-30 IST the V72 drill with the scheduler fixture produced 9,447,285 bytes in 25,662 ms and restored the archive in 76,000 ms. An earlier V72 run with the catalog fixture took 8,140 ms to dump and 28,362 ms to restore. In the final run the restored catalog and scheduler relationships and ordered successful Flyway entries, including their checksums, matched the source. With `-CheckIndex`, the drill created the installed PostgreSQL `amcheck` extension in the disposable restore only. The structural check with heap cross-check passed on `facility.location_zone_catalog_idx`. This result covers one restored index.

The continuation's V74 drill wrote 10,003,192 bytes in 14,130 ms and restored the archive in 36,483 ms. The catalog, scoped scheduler result, correlation ID and ordered Flyway checksums matched. The same restored B-tree passed `amcheck`. Both temporary databases and the archive were removed.

On 2026-12-06 IST the V77 drill wrote 11,157,240 bytes in 5,904 ms and restored them in 19,528 ms. The restored catalog scope, scheduler evidence, migration history and selected B-tree passed. Both disposable databases were removed. The development database remained at V70.

The V78 drill on the same date wrote 11,749,371 bytes in 5,524 ms and restored them in 17,749 ms. Catalog, scope, scheduler evidence, migration history and the restored index check passed. Reconciliation found zero disposable databases after the drill.

The V79 drill wrote 12,111,388 bytes in 5,172 ms and restored them in 15,749 ms. It verified the restored catalog, scope, scheduler evidence, Flyway migration history and B-tree cross-check. The drill removed its archive and disposable databases.

## Maintenance and retention

1. Record the planned scope, owner, start, end and approved change. Use the Console maintenance windows to prevent new scheduled work within the affected scope.
2. Inspect active scheduler executions, delivery attempts and worker heartbeat. Allow in-flight work to finish and confirm that active claims are drained before removing fixtures or applying maintenance.
3. Review Integrator's backlog and dead letters, then match transaction and outbox records by correlation ID. Apply retry and recovery through the existing reviewed commands.
4. For a migration, inspect Flyway history, run the seeded upgrade on isolated PostgreSQL and restore a verified backup in a disposable target before authorizing the live change. If deployment fails, preserve failed-run evidence and route rollback or repair through the migration owner.

The scheduler archives up to 200 eligible operational log entries in each run. Copilot hides expired conversations at 30 days and authorizes bounded erasure. Support retains evidence facts for 90 days and preserves the audit timeline. Keep audit, integration payload and automation history access scoped. Changes to their retention and export procedures require a documented policy for the deployment. See the [Console operating guide](operations.md), [Copilot retention contract](copilot.md), and [Support evidence rules](support.md).

An operator with `console.job.manage` can preview the next archive batch through `GET /api/v1/console/tenants/{tenant}/warehouses/{warehouse}/retention-preview?days=90`. The read reports at most 200 eligible rows and whether more candidates exist. Actual archival can skip locked rows. The preview does not move records or run a job.

### Operational procedures

| Situation | Operator action and evidence |
| --- | --- |
| Readiness | Check the configured loopback listeners and their owning processes before startup. Verify PostgreSQL with `local-postgres.ps1 -Action Status`, Keycloak discovery against the configured issuer, and Spring with `GET /actuator/health`. Verify a signed application read through the frontend origin. Start the worker only after the database and API checks pass. |
| Planned shutdown | Open a maintenance window for the approved scope. Confirm active executions and deliveries finish or have a recorded incident. Stop the processes you own using their original service or console controls. Keep shared PostgreSQL and Keycloak running while other applications depend on them. Review the next startup for stale attempts and ambiguous device outcomes. |
| Failed deployment | Record the artifact checksum, last healthy configuration, Flyway version and correlated failure first. Restore a previous artifact only after verifying schema compatibility. For an incompatible database change, rehearse the approved recovery in a disposable database and obtain approval before changing service routing or database state. Keep migration repair with the migration owner. |
| Credential rotation | Identify the consumer and the identity or provider that issued the credential. Issue the replacement through that system, store it using the approved secure setup and update only its consumers. Verify an authorized read and a rejected request with the revoked credential where the issuer supports that check. Restart only affected services in the approved window. Keycloak logout revokes the associated session. An already issued JWT can remain valid until its expiry, so use the application-side disable or revoke control when immediate access removal is required. |
| Incident escalation | Capture the environment, affected warehouse, UTC observation time, correlation ID and fixed error codes. Check the Console, Integrator and relevant audit records before escalating to the application or database owner. Keep credentials, bearer tokens and unmasked payloads out of tickets and logs. Record decisions and supporting evidence in Support. Business recovery stays subject to the existing review and approval flow. |

### Verified local operating checks

The 2026-12-06 IST V79 run used a checksum-verified, isolated backend package. `start-warehouseos.ps1 -TestDatabase -Ai` verified the backend on 18082, frontend on 5174 and loopback engine on 18083. A signed request through Vite identified `warehouse_os_test` and returned the instance database status `SAMPLED`. The stop command gracefully stopped those three managed services. PostgreSQL, Keycloak, the development backend and frontend and the Oracle listener kept their original listener identities.

The V79 Java suite verified that maintenance suppresses new claims and that a controlled in-flight job can finish during shutdown while another remains queued. It exercised the scoped retention preview without moving logs, instance health and aggregate authorization, and creation and acknowledgement of duplicate-suppressed `JOB_TIMED_OUT` and `MISSING_HOST_HEARTBEAT` alerts. Alert evidence came from the scheduler fixture. The operations Copilot tests read approved configuration, policy, maintenance and database evidence, rechecked permissions after revocation and rejected administrative mutations.

Production deployment, load saturation, multi-node failure recovery, external alert delivery and production retention approvals remain outside these local observations. The intermittent Workbench engine timeout has no confirmed root cause. Test runs use one Edge worker and separate build directories to reduce memory pressure and avoid replacing a running JAR.

First open a maintenance window to prevent new claims for the planned scope. Review active jobs and delivery attempts before shutdown. Scheduler shutdown stops new claims and lets the current handler complete and record its outcome for up to 15 seconds, or until its execution deadline if sooner. It then requests interruption and waits up to two more seconds. A handler that outlasts the wait can leave an expired claim for scheduler recovery. Review expired attempts, delivery acknowledgements and device outcomes before retrying work. The launcher uses graceful console shutdown for processes it owns.

### Data retention and export

| Data | Existing control | Operator responsibility |
| --- | --- | --- |
| Audit history | Scoped `audit.read` for history and a global grant for security events. The runtime appends event evidence. | Agree the retention period and legal holds before scheduling an archive or removal. Use references and correlation IDs for incident handoffs. |
| Integrator payloads | Scoped `integration.payload` exposes masked original and transformed projections. Replay keeps the immutable original. | Preserve payloads needed for open investigations or replay. A payload purge or unrestricted export requires a separate retention decision and verification. |
| Copilot conversations | Conversations expire after 30 days. Authorized users can request bounded content erasure. | Verify the operator's scope and record the erasure outcome. Retain only the audit metadata and references the existing contract preserves. |
| Support incident evidence | Facts are retained for 90 days and support a scoped, bounded redaction action. The incident timeline remains. | Check open investigations and required preservation before running a redaction batch. |
| Automation events | Scoped reads retain immutable command, acknowledgement and event evidence. | Preserve command and business links needed to investigate ambiguous physical outcomes. Automated history purge remains pending. |
| Diagnostic data export | Workbench CSV export uses `ai.sql.export`, the underlying domain grant, approved projections and the execution row cap. | Confirm the business purpose, destination and recipient's authorization. Record the scope and correlation ID and apply the recipient's retention policy. Keep restricted data in the approved destination. |

## Local security review

The local API uses a signed JWT in the Authorization header, with a fixed issuer, audience and signature algorithm. Mutating API calls use a stateless bearer flow. The Vite proxy supplies same-origin browser access. The test checks that an unrelated origin receives no CORS grant. The API sets a deny-frame Content Security Policy and omits referrers. Local deployment serves over loopback and requires separate deployment design before network exposure.

| Boundary | Evidence from the isolated regression and source review |
| --- | --- |
| Keycloak and IAM | Signed fixtures rejected an invalid signature, an expired access token and real tokens from the wrong audience or issuer. The foundation suite checked disabled profiles, revoked grants, request validation, warehouse scoping and signed audit access. |
| Integration egress and service identities | The signed service fixture checked disabled-source denial and authorized warehouse binding. Local HTTP delivery accepts configured literal loopback receivers with bounded paths and deadlines. It rejects the application's own port and sends requests without redirects or proxy routing. A separate exposure review is needed before allowing non-loopback receivers. |
| AI and automation | Python fixture requests checked the internal bearer and typed input bounds. Signed automation checks bound each simulator to its registered device and warehouse. The simulator endpoint has an 8 KiB payload cap. SQL Workbench uses its own read-only role and query deadlines. |
| Operational evidence | Anonymous and malformed bearer requests retain server-assigned correlations. Instance diagnostics require the global permission. A signed viewer was denied. Scoped retention preview leaves both source and archive intact. |

Rate and response limits vary by module. Copilot, Workbench, Integrator and Automation have explicit limits for their own interfaces. A deployment-wide request budget and proxy/browser security policy still need a deployment-specific review.

The metrics endpoint is an authenticated aggregate JSON read. Actuator exports health only. A process timer records each completed servlet request separately from Spring's route-tagged timer. It has two outcomes for non-errors and HTTP errors, with no URI, tenant, warehouse or entity labels. A signed V77 regression reduced Spring's URI limit to four. The process counter still recorded all eight intervening requests, including the unauthorized request. The counts reset when the process restarts. Prometheus export and separate operational retention reviews remain open.

### Dependency findings

On 2026-11-29 IST, the npm lockfile audit found zero known advisories in production frontend dependencies. OSV found zero matches for 91 Maven libraries matched by checksum to the Phase 18 executable. The embedded Spring Boot jarmode tools artifact was unmapped. The initial Python scan identified three affected packages.

| Previously installed | Advisory and affected functionality | First patched release | Verified pin and mitigation |
| --- | --- | --- | --- |
| `starlette 0.52.1` | GHSA-82w8-qh3p-5jfq. High severity resource limits for URL-encoded forms. [Form advisory](https://github.com/advisories/GHSA-82w8-qh3p-5jfq) | 1.3.1 | `1.3.1` with FastAPI `0.136.3`. Internal requests continue to use bounded JSON bodies and bearer authentication. |
| `starlette 0.52.1` | GHSA-wqp7-x3pw-xc5r. High severity Windows static-file path handling. [StaticFiles advisory](https://github.com/advisories/GHSA-wqp7-x3pw-xc5r) | 1.1.0 | `1.3.1`. The engine exposes only fixed JSON routes. |
| `starlette 0.52.1` | GHSA-86qp-5c8j-p5mr. Moderate severity URL reconstruction from the Host header. [Host advisory](https://github.com/advisories/GHSA-86qp-5c8j-p5mr) | 1.0.1 | `1.3.1`. Spring and the engine still enforce their own signed and internal bearer identities. |
| `starlette 0.52.1` | GHSA-jp82-jpqv-5vv3. Low severity hostname reconstruction from a request path. [Authority advisory](https://github.com/advisories/GHSA-jp82-jpqv-5vv3) | 1.3.0 | `1.3.1`. The engine continues to bind to loopback. |
| `starlette 0.52.1` | GHSA-x746-7m8f-x49c. Moderate severity `HTTPEndpoint` dispatch for unusual methods. [Dispatch advisory](https://github.com/advisories/GHSA-x746-7m8f-x49c) | 1.1.0 | `1.3.1`. FastAPI registers explicit route methods. |
| `langgraph-sdk 0.3.15` | GHSA-fvww-7h3r-vfhp. High severity resource action filters in hosted SDK authorization. [SDK advisory](https://github.com/advisories/GHSA-fvww-7h3r-vfhp) | 0.4.4 | `0.4.14` with LangGraph `1.2.24`. WarehouseOS runs an in-process graph behind the engine's own bearer check. |
| `pytest 9.0.2` | GHSA-6w46-j5rx-g56g. Moderate severity UNIX test temporary-directory handling. [Temporary directory advisory](https://github.com/advisories/GHSA-6w46-j5rx-g56g) | 9.0.3 | `9.0.3`. This is a test dependency. |

On 2026-11-30 IST, the Windows Python 3.12 acceptance environment installed all 49 pins from the patched lock. `python -m pip check` succeeded and `python -m pytest -q` passed all 121 tests. Starlette's test client emitted one AnyIO deprecation warning. OSV returned zero current matches for the exact 49 pins. The project's local virtual environment was also upgraded and passed `pip check`.

On 2026-12-06 IST, installed metadata matched the lock for Starlette 1.3.1, LangGraph SDK 0.4.14 and pytest 9.0.3. The recheck of all 49 pinned versions returned zero matches from OSV. This reverified the three previous package remediations against the advisory database at the time of the check. [Starlette](https://github.com/advisories/GHSA-82w8-qh3p-5jfq) [LangGraph SDK](https://github.com/advisories/GHSA-fvww-7h3r-vfhp) [pytest](https://github.com/advisories/GHSA-6w46-j5rx-g56g)

### Scheduler plan baseline

On 2026-11-29 IST, `database/benchmark-scheduler.sql` exercised the priority and availability read against 12,000 synthetic scheduler executions with 1,200 queued candidates. PostgreSQL chose `console_execution_queue_idx`. The plan returned 32 rows with 37 shared buffer hits and 0.111 ms measured execution time. Over 40 server-side probes, the median was 0.047 ms and P95 was 0.161 ms. All probes found 32 candidates. The script rolled back and a separate read found zero matching fixture tenants.

The baseline measures the candidate read before claiming a job. It excludes network latency, row-locking under concurrent workers and the handler's own runtime. The sample supports neither a P99 claim nor production throughput. Run the SQL file against the isolated test database with the owner role after test workers have drained. It checks the database name before constructing fixtures and rolls back on completion.

### Signed API read baseline

On 2026-11-30 IST, `node scripts/benchmark-warehouse-reads.mjs --engine` completed 210 signed reads through Vite with two concurrent clients and zero errors. The throughput was 41.6 requests per second, with a median of 36.59 ms and a P95 of 82.76 ms. The backend working set was 170.8 MiB before and 357.9 MiB after. Both boundary samples reported zero visible PostgreSQL lock waits and zero pending pool requests. The measurements cover a single local synthetic run. Boundary samples can miss transient waits. The 30 observations per route are too few for a useful P99 comparison.

| Scoped read | Median ms | P95 ms |
| --- | ---: | ---: |
| Inventory reservations | 28.88 | 94.44 |
| Outbound eligibility history | 35.61 | 75.16 |
| Wave allocations | 36.73 | 59.66 |
| Execution task queue | 43.98 | 72.23 |
| Shipment confirmations | 31.87 | 56.69 |
| Scheduler executions | 36.74 | 95.23 |
| Integration deliveries | 39.00 | 103.77 |

The optional local Workbench parser probe completed all 30 fixed validation requests without error. Its median was 6.18 ms and P95 was 11.76 ms. It used the patched Python engine with an internal bearer. The measurement covers the fixed parser request under the isolated test conditions. The intermittent `ENGINE_TIMEOUT` observed earlier did not recur during these probes.

On 2026-12-06 IST, the V76 benchmark used the same seven reads and two concurrent clients. It completed 210 requests at 57.99 requests per second with a 31.66 ms median, a 53.49 ms P95 and zero errors. Backend working set rose from 234.3 to 298.6 MiB during the sample. Seven samples taken while the workload was running reported zero visible lock waits, zero pending pool requests and zero database timeouts. The separate 30-request parser probe had a 4.78 ms median and a 6.86 ms P95 with zero errors. Sampling can miss short waits, and the results apply to the isolated synthetic workload.

| V76 scoped read | Median ms | P95 ms |
| --- | ---: | ---: |
| Inventory reservations | 27.66 | 43.46 |
| Outbound eligibility history | 31.27 | 48.30 |
| Wave allocations | 34.06 | 73.28 |
| Execution task queue | 40.47 | 70.73 |
| Shipment confirmations | 26.86 | 34.77 |
| Scheduler executions | 31.03 | 51.50 |
| Integration deliveries | 34.20 | 51.27 |

To repeat the benchmark, run the signed receiving-to-dispatch browser scenario with the controlled delivery worker and receiver. Keep the isolated services and fixture running for the benchmark, set `WAREHOUSE_BENCHMARK_ORIGIN` to the test Vite origin and supply the verification bearer in `WAREHOUSE_TEST_ADMIN_TOKEN`. The script checks the database, exact fixture marker and populated read collections before sampling. `--engine` uses the isolated engine port and internal bearer already present in the verification process. Stop workers and remove their fixture after collecting the results.

The V77 mixed read run on 2026-12-06 IST reported 70.06 requests per second across 210 signed reads with a 26.60 ms median, 45.65 ms P95 and 59.89 ms pooled P99. No requests failed. Five in-flight snapshots showed zero visible lock waits and zero pending pool requests. Per-route samples remain at 30. The 30 loopback parser calls completed with a 4.00 ms median and 8.94 ms P95 and zero errors.

### Signed workflow write samples

Set `WAREHOUSE_E2E_WRITE_SAMPLES=true` in the isolated authenticated Edge run to record responses for the receiving-to-dispatch workflow. The test checks the database context before opening fixtures. The 2026-11-30 IST workflow passed and recorded eight successful responses. The timings include local request and response handling.

| Operation | Samples | Observed time |
| --- | ---: | ---: |
| Outbound eligibility | 1 | 165.88 ms |
| Wave allocation preview | 2 | 94.23–237.02 ms |
| Wave release with inventory reservations | 2 | 331.11–377.32 ms |
| Shipment confirmation | 1 | 181.71 ms |
| Integration subscription | 1 | 62.07 ms |
| Scheduler enqueue | 1 | 52.89 ms |

The shipment delivery reached acknowledged status after 1,057.07 ms including browser navigation and polling. This run did not sample a direct task assignment write. Use the separate read baseline for task queue latency. These samples provide individual operation durations. Sustained write throughput, tail latency and contention under competing write workloads still require larger controlled runs.

The 2026-12-06 IST V76 workflow recorded eight successful responses. Outbound eligibility took 162.11 ms, the two wave previews took 120.97 and 295.87 ms, and the two wave releases with reservations took 237.21 and 443.75 ms. Shipment confirmation took 239.26 ms, integration subscription took 22.70 ms, and scheduler enqueue took 25.15 ms. End-to-end delivery acknowledgement took 1,235.61 ms including navigation and polling.

The V77 workflow recorded ten successful responses. Outbound eligibility took 261.17 ms, wave previews took 80.15 and 263.50 ms, and wave releases took 230.30 and 381.11 ms. Task claim took 64.33 ms, task start took 53.23 ms and shipment confirmation took 224.48 ms. Integration subscription took 58.08 ms and scheduler enqueue took 53.56 ms. Acknowledgement took 1,274.32 ms including browser navigation and polling.

### Same-balance reservation workload

Run `node scripts/benchmark-warehouse-reads.mjs --engine --reservations` with the same signed receiving-to-dispatch fixture and test services. `--reservations` places two synthetic units through purchase order, receiving, quality inspection and putaway. Setup reads and writes are excluded from timing. Two clients then make 100 reserve-and-release pairs each against one stored balance. Each demand and reservation uses its normal API and the script stops issuing new pairs after an error. It verifies active and released reservation counts, before-and-after stock positions and stock ledger entries. Cleanup removes the synthetic tenant after the workers stop.

On 2026-12-06 IST the V77 run completed 400 writes at 60.17 requests per second with zero errors. Thirteen in-flight snapshots saw at most one visible PostgreSQL lock wait and no pending pool requests or database timeouts. The backend working set measured 378.1 MiB before the combined benchmark and 389.4 MiB afterward. All 200 reservations were released and the balance retained two units and three preceding stock ledger entries.

| Operation | Samples | Median ms | P95 ms | P99 ms |
| --- | ---: | ---: | ---: | ---: |
| Reserve | 200 | 33.90 | 70.10 | 87.33 |
| Release | 200 | 24.26 | 48.69 | 64.93 |

The result applies to one synthetic balance, two clients and the local test stack. The next benchmark measures other warehouse operations under a mixed read and write workload.

### Mixed receiving-to-dispatch workload

On 2026-12-06 IST, three authenticated Edge workflows used separate, disposable warehouses and a loopback integration receiver. Each window ran two bounded readers while a third client completed the business workflow. It measured 12 inventory reserve-and-release pairs per run and sampled outbound eligibility, wave planning and release, task claim, pick confirmation, packing, staging, shipment confirmation, scheduler and integration operations. Acknowledged shipment deliveries took 612.97 to 2,217.31 ms including browser navigation and polling.

| Measured traffic | Requests | Median ms | P95 ms | P99 ms | Errors |
| --- | ---: | ---: | ---: | ---: | ---: |
| All sampled traffic | 907 | 39.31 | 96.38 | 217.91 | 0 |
| Reads | 790 | 38.61 | 82.79 | 150.37 | 0 |
| Writes | 117 | 41.51 | 222.23 | — | 0 |
| Inventory reserve | 36 | 38.65 | 77.63 | — | 0 |
| Inventory release | 36 | 21.87 | 59.87 | — | 0 |

The three measured windows totalled 176.38 seconds and averaged 5.14 sampled requests per second. The other write medians were 84.44 ms for eligibility, 101.34 ms for wave preview, 194.00 ms for wave release, 40.68 ms for task claim, 141.69 ms for pick confirmation, 107.09 ms for packing, 65.65 ms for staging confirmation, 230.69 ms for shipment confirmation, 27.39 ms for scheduler enqueue and 21.22 ms for subscription. These operation samples had three or six observations each.

Backend working set was 334.7 MiB before the benchmark and 313.8 MiB afterward, with an OS-reported process peak of 385 MiB. Available host memory was 742.3 MiB before the first run and 1,474.5 MiB after the three browser workers exited. One during-run host check observed 291 MiB available. Each run verified released reservations, unchanged stock during reservation, conserved allocations through picking and packing, zero unshipped balance after dispatch and acknowledged delivery. During-operation sampling returned 327 database observations with zero timeouts, visible lock waits or pending pool requests. Short waits can fall between samples. The separate same-balance workload observed one lock wait under simultaneous writes.

To repeat the workload, start the isolated Edge verification environment with the local scheduler, receiver and signed identities. Run the following from the repository root in the prepared verification process. The report is generated from an ignored local log.

```powershell
$env:WAREHOUSE_E2E_MIXED_WORKLOAD = 'true'
$workloadLog = Join-Path (Get-Location) '.local/mixed-workload.log'
Push-Location frontend
try {
    npm.cmd run test:e2e -- --timeout=240000 --grep "receives, allocates, picks" --repeat-each=3 --workers=1 --max-failures=1 *> $workloadLog
    if ($LASTEXITCODE -ne 0) { throw 'Mixed workload failed. Review the isolated run log.' }
} finally {
    Pop-Location
    Remove-Item Env:WAREHOUSE_E2E_MIXED_WORKLOAD -ErrorAction SilentlyContinue
}
node scripts/summarize-mixed-workload.mjs $workloadLog 3
```

The benchmark pace includes browser workflows and scheduled read intervals. The mixed workload used one writer and two readers. It did not estimate saturation throughput or production tail latency. Stop the isolated worker processes and remove only the verification fixtures afterward.

### Workbench timeout investigation

The regression reproduced a statement timeout for `REPLENISHMENT_DEPENDENCY` on the original all-execution-findings view. V72 points that template to a dedicated security-barrier view. It preserves the existing warehouse lease and read permission and restricts the scan to replenishment and posted arrival evidence. The signed suite exercised the registered template during a real replenishment workflow.

Three isolated comparisons in a synthetic warehouse with no replenishment rows measured planning and execution separately. From 2026-11-29 to 2026-11-30 IST, the legacy projection took 369.493 to 425.568 ms to plan and 0.229 to 0.625 ms to execute. The dedicated projection took 0.681 to 1.481 ms to plan and 0.297 to 0.711 ms to execute. These measurements show lower planning overhead for the tested query. Intermittent timeout causes and behavior under representative workload remain open. The statement and lock deadlines remained 2,500 ms and 200 ms.

Run `database/benchmark-replenishment.sql` with `psql` against the isolated `warehouse_os_test` at V72 or later after test workers have drained. Use the authorized cluster administrator only for this session so the script can switch to `warehouse_diagnostics` before measuring. The script creates one synthetic warehouse and scope lease inside a transaction and rolls back both. The plan for the legacy projection can hit its original deadline. The dedicated query must complete under the same limits.

At V74 the same command also measures `MISSING_PICK_TASK`. A V73 full run had returned `STATEMENT_TIMEOUT` for that template. The V74 leased view checks the committed allocation and pick-task evidence directly. On 2026-11-30 IST, the broad and dedicated projections planned in 49.446 ms and 1.417 ms respectively and executed in 0.782 ms and 0.345 ms. The same comparison measured 643.691 ms versus 0.707 ms of planning for replenishment. Both comparisons used a synthetic warehouse with no matching diagnostic rows. All 31 templates passed in the full V74 run at the original limits. Timing for larger work queues and intermittent AI engine failures remains open.

A V76 automation investigation recorded `ENGINE_TIMEOUT` on its registered Workbench parser request. The rerun verified authenticated Python readiness and one approved parser request before starting Java tests. In that run the engine took 35,156 ms to become ready and the preflight took 226 ms. The rerun passed and later V77 parser samples also passed. The measurements separate engine initialization and steady-state parsing from SQL execution. The intermittent failure's cause remains unconfirmed and the application keeps its existing engine, statement and lock deadlines.

Keep verification artifacts in a separate ignored source or build directory when the active Windows backend is serving the development JAR. A development JVM can hold the file open and prevent Maven's Spring Boot repackage step from renaming it. An isolated test database alone does not isolate build outputs.
