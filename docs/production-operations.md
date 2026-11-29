# WarehouseOS production operations

## Database and process health

Use `GET /actuator/health` for readiness and the Console Health Check Dashboard for warehouse results. The local profile exposes instance-wide evidence at `GET /api/v1/operations/instance`. It requires the global `operations.instance.read` grant. Migration V71 grants it to the built-in platform administrator. Use the returned correlation ID to match backend log entries and any related audit trail.

The instance read reports aggregate HTTP count, error count, mean latency and rolling maximum latency from Micrometer. It reports available Hikari pool gauges, database size, table scan statistics, estimated live tuples, and session waits visible to the database runtime role. Scan counters are PostgreSQL statistics since the last reset. Session counts can understate instance-wide contention because the runtime login lacks elevated activity visibility. Replica recovery describes the connected server. Primary-side streaming health, replication lag and migration history require a separate authorized database operator login.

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

The signed scheduler regression checked that maintenance prevented new claims, that simultaneous claimants could claim a waiting execution only once and that an expired claim could not complete a newer attempt. A planned shutdown drill with in-flight work still requires separate verification.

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

The metrics endpoint is an authenticated aggregate JSON read. Actuator exports health only. It introduces no Prometheus listener or scrape service and does not label metrics with tenant, warehouse or entity IDs. Prometheus export, separate operational retention reviews, representative workload benchmarks and production certification require additional verification.

### Dependency findings

On 2026-11-29 IST, the npm lockfile audit found zero known advisories in production frontend dependencies. OSV found zero matches for 91 Maven libraries matched by checksum to the executable Phase 18 bundle. The scan left the embedded Spring Boot jarmode tools artifact unmapped. Phase 19 added no library dependencies. OSV matched advisories against three of 49 pinned Python dependencies. The matches confirm affected versions. Exposure in WarehouseOS still requires a review of the actual interfaces in use.

| Package | Advisory severity | Current boundary and remediation |
| --- | --- | --- |
| `starlette 0.52.1` | High, moderate and low | The engine exposes fixed loopback bearer-authenticated JSON routes. Source review found no StaticFiles mount or form consumption. Update FastAPI and Starlette together within their compatibility requirements and rerun the AI and browser suites. [Form resource advisory](https://github.com/advisories/GHSA-82w8-qh3p-5jfq) · [Windows StaticFiles advisory](https://github.com/advisories/GHSA-wqp7-x3pw-xc5r) · [Host validation advisory](https://github.com/advisories/GHSA-86qp-5c8j-p5mr) · [URL authority advisory](https://github.com/advisories/GHSA-jp82-jpqv-5vv3) · [Method dispatch advisory](https://github.com/advisories/GHSA-x746-7m8f-x49c) |
| `langgraph-sdk 0.3.15` | High | The WarehouseOS engine uses a local graph with its own fixed internal bearer. Review transitive SDK usage and update the compatible LangGraph stack. [SDK authorization advisory](https://github.com/advisories/GHSA-fvww-7h3r-vfhp) |
| `pytest 9.0.2` | Moderate | The test dependency uses local fixture directories. Update the test toolchain and rerun isolation checks. [Temporary directory advisory](https://github.com/advisories/GHSA-6w46-j5rx-g56g) |

### Scheduler plan baseline

On 2026-11-29 IST, `database/benchmark-scheduler.sql` exercised the priority and availability read against 12,000 synthetic scheduler executions with 1,200 queued candidates. PostgreSQL chose `console_execution_queue_idx`. The plan returned 32 rows with 37 shared buffer hits and 0.111 ms measured execution time. Over 40 server-side probes, the median was 0.047 ms and P95 was 0.161 ms. All probes found 32 candidates. The script rolled back and a separate read found zero matching fixture tenants.

The baseline measures the candidate read before claiming a job. It excludes network latency, row-locking under concurrent workers and the handler's own runtime. The sample supports neither a P99 claim nor production throughput. Run the SQL file against the isolated test database with the owner role after test workers have drained. It checks the database name before constructing fixtures and rolls back on completion.

### Workbench timeout investigation

The regression reproduced a statement timeout for `REPLENISHMENT_DEPENDENCY` on the original all-execution-findings view. V72 points that template to a dedicated security-barrier view. It preserves the existing warehouse lease and read permission and restricts the scan to replenishment and posted arrival evidence. The signed suite exercised the registered template during a real replenishment workflow.

Three isolated comparisons in a synthetic warehouse with no replenishment rows measured planning and execution separately. From 2026-11-29 to 2026-11-30 IST, the legacy projection took 369.493 to 425.568 ms to plan and 0.229 to 0.625 ms to execute. The dedicated projection took 0.681 to 1.481 ms to plan and 0.297 to 0.711 ms to execute. These measurements show lower planning overhead for the tested query. Intermittent timeout causes and behavior under representative workload remain open. The statement and lock deadlines remained 2,500 ms and 200 ms.

Run `database/benchmark-replenishment.sql` with `psql` against the isolated `warehouse_os_test` at V72 or later after test workers have drained. Use the authorized cluster administrator only for this session so the script can switch to `warehouse_diagnostics` before measuring. The script creates one synthetic warehouse and scope lease inside a transaction and rolls back both. The plan for the legacy projection can hit its original deadline. The dedicated query must complete under the same limits.

Keep verification artifacts in a separate ignored source or build directory when the active Windows backend is serving the development JAR. A development JVM can hold the file open and prevent Maven's Spring Boot repackage step from renaming it. An isolated test database alone does not isolate build outputs.
