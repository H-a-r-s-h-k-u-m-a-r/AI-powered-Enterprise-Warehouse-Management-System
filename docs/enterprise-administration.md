# Enterprise administration

## Run the local stack

Use JDK 21, the prepared PostgreSQL database, the existing local Keycloak installation, and the frontend's locked dependencies. Select a packaged JAR compatible with the database you are opening. The launcher copies it to an ignored runtime directory and verifies the copy's checksum. Build application artifacts in a different directory from a running JVM's executable.

```powershell
.\start-warehouseos.ps1 -BackendJar '<path to the approved JAR>' -BackendPort 8082
.\status-warehouseos.ps1
.\stop-warehouseos.ps1
```

Open [the local frontend](http://127.0.0.1:5173) after readiness. `-Open` opens it after the readiness checks. `-Ai` starts the prepared loopback Python engine with a new per-start token on a stack whose backend and AI ports are free. The launcher keeps automatic Flyway migration and the scheduler worker disabled. Manage migration and scheduled-job activation as separate authorized operations.

For the existing development stack, open the frontend on 5173 and select **Sign in with Keycloak**. Enter the provisioned account credentials directly on the local `warehouseos` realm sign-in page at port 8180. The authorized platform administrator subject is already bound. For account recovery, use the separate local Keycloak administrator workflow in the identity guide. [Identity and audit guide](identity-and-audit.md)

The launcher reuses reachable local services with the expected readiness response. If a port belongs to another program, choose a different port. Keep the frontend origin in the Keycloak browser client's allowed redirect and logout URLs. Status reports the recorded and listening PIDs, readiness, URLs, ownership and logs. Shutdown signals only processes created by that launcher instance. It checks the original process start time and refuses a console shared with another process. A PostgreSQL cluster started by the launcher uses smart shutdown. Reused PostgreSQL, Keycloak, backend and frontend processes stay running. Logs live under the ignored `.local/launcher` directory.

Use `-Ai` with the prepared Python virtual environment and a free backend port. The launcher generates a new internal bearer for Python and Spring and waits for authenticated Python readiness before starting Spring. The isolated V76 check used `-TestDatabase -Ai -Realm warehouseos-test -BackendPort 18082 -FrontendPort 5174 -AiPort 18083` and stopped the three managed processes after checking readiness.

For isolated checks, use `-TestDatabase -Realm warehouseos-test -Instance <name>` with free backend and frontend ports and a packaged JAR matching the isolated database. Provision the test database and its realm first. Configure the test frontend origin in the test realm before checking authentication.

## Provision an authorized local demo user

1. Open the [local Keycloak admin console](http://127.0.0.1:8180/admin/) and choose the `warehouseos` realm for development or `warehouseos-test` for an isolated demo. Sign in using your existing administrator account.
2. Create a distinct user for the demo. Enter their password directly in Keycloak, mark it temporary when the operator should choose their own on first login, and give the user ID to the WarehouseOS administrator. Keep passwords in the IdP and out of commands and project files.
3. Sign in to WarehouseOS as the application administrator. Under **Identity and access**, register the exact Keycloak user ID as the subject. Add a `WAREHOUSE_VIEWER` grant for the demo tenant and warehouse. Choose `WAREHOUSE_MANAGER` only for an operator authorized to make changes. An authorized tenant administrator can be selected through the existing IAM control when the work requires tenant-wide access.
4. Open the frontend URL reported by `status-warehouseos.ps1` in a separate browser session. Use [port 5173](http://127.0.0.1:5173) for the existing development stack and [port 5174](http://127.0.0.1:5174) for the example isolated stack. Choose **Sign in with Keycloak**, use the demo account, and select its assigned warehouse. Scoped application data requires an enabled WarehouseOS profile and grant.
5. To remove demo access, revoke the grant in WarehouseOS. Disable the profile for immediate application denial and disable the Keycloak user if they no longer need identity access.

For a new database with no application administrator, use the approved first-administrator binding in the identity guide. Apply it to an administrator you control and use the normal IAM UI thereafter for demo users. If Keycloak was recovered with a temporary administrator, use that identity to establish a permanent administrator. Sign in separately as the permanent administrator and verify admin access before removing the temporary account. [Identity and audit guide](identity-and-audit.md)

### Create and remove a synthetic warehouse

Run the demo against the isolated `warehouse_os_test` backend and the `warehouseos-test` realm with the signed browser fixture environment, local AI engine, simulator services and loopback delivery receiver prepared. Use the existing verification settings for Operations, Automation, Support, Recovery and Prediction. The signed session must identify the isolated database before the script creates the tenant. The command prints the demo tenant code before it starts so an interrupted run can be reconciled.

```powershell
.\scripts\provision-warehouseos-demo.ps1 -Action Create
```

Use the returned `DEMO_` tenant when assigning access. The scenario creates the catalog, receiving and shipment evidence, warehouse stock transactions, released waves, picking and packing records, simulated automation, delivery history and synthetic prediction evidence through signed application workflows. It adds a planned ASN and route and links a Support incident to the synthetic scheduler execution. All records belong to the identified synthetic tenant.

After stopping the isolated backend and workers, remove the exact demo tenant. The database cleanup checks both the tenant code and the generated name. The normal development database remains outside the cleanup target.

```powershell
.\scripts\provision-warehouseos-demo.ps1 -Action Remove -TenantCode '<printed DEMO_ code>' -WhatIf
.\scripts\provision-warehouseos-demo.ps1 -Action Remove -TenantCode '<printed DEMO_ code>'
```

## Effective settings and feature flags

V73 adds append-only `config.setting_target` and `config.setting_revision`. A revision holds a typed value or an explicit inheritance instruction. It records the actor, creation time and correlation ID. The runtime role cannot update or remove revisions. Settings currently cover two operational options.

| Setting | Type | Default and effect |
| --- | --- | --- |
| `OPERATIONS_LOG_RETENTION_DAYS` | Integer from 30 to 3650 | Defaults to 90 days. The retention preview uses it when no cutoff is supplied. A new retention job defined with `{}` stores the resolved value in its job parameters. Existing definitions and already queued executions retain their parameters. |
| `OPERATIONS_RETENTION_PREVIEW` | Boolean | Defaults to `true`. A `false` override hides the optional dry run after the caller's ordinary authorization check. It leaves archival authorization, inventory protection and approval enforcement in force. |

Lookup precedence from highest to lowest is zone plus process, zone, warehouse plus process, warehouse, company, tenant, system, and the installed default. Process overrides currently use `OPERATIONS`. The job and preview consumers resolve the `OPERATIONS` context of the warehouse. They have no zone-specific execution context. Scope relationships are checked in Spring and PostgreSQL. Deployment credentials, token issuer and runtime privileges remain deployment configuration.

| Request | Contract |
| --- | --- |
| `GET /api/v1/administration/settings/{code}` | Inspect the local and effective revision, including where the effective value came from. |
| `GET /api/v1/administration/settings/{code}/history` | Read local revisions, newest first. Use `page` and `size`. |
| `PUT /api/v1/administration/settings/{code}` | Publish `{"value":120}`, `{"value":false}`, or `{"inherit":true}` with the exact local `If-Match` revision. Use `"0"` for a scope with no local revision. |
| `GET /api/v1/administration/tenants/{tenant}/warehouses/{warehouse}/summaries/settings` | Read the two allowlisted values effective for the warehouse's operations process. Results include the scope source and any stored revision and correlation ID. |

Use `tenantId`, `companyId`, `warehouseId`, `zoneId` and `process` as applicable, including any ancestors. Omit all query fields for system scope. `administration.config.read` and `administration.config.manage` are checked at the requested scope. Publishing a System revision requires a global grant. The business audit and the setting publish commit in the same transaction.

## Business policies

Use the existing domain editors for receiving, putaway, inventory, outbound, allocation, wave release, replenishment, picking, shipping and automation configuration. Each domain owns validation and how its revisions become effective. The outbound and shipping publishers acquire the same warehouse lock as trailer loading. They reject a new revision while a load is open or closed and allow a new revision after loads leave those states. Warehouse plans are still revalidated by their domain services. [Domain architecture](architecture.md)

`GET /api/v1/administration/tenants/{tenant}/warehouses/{warehouse}/policies` lists readable policy families. Append the family identifier to retrieve recorded revisions. Each history entry marks the current revision for its business key. The read applies both the administration and domain grants. Automatic defaults and in-place putaway changes still follow the individual domain contracts.

### Warehouse policy drafts

Append `/{family}/drafts` to the scoped policies path. The supported identifiers are `RECEIVING`, `PUTAWAY`, `INVENTORY`, `OUTBOUND`, `SHIPPING`, `ALLOCATION`, `WAVE_RELEASE`, `PICKING` and `AUTOMATION`. Replenishment shares the wave release policy. A draft stores an immutable copy of the native write input and the installed policy revision it was based on. The current policy remains effective while a draft is prepared and validated. Change a proposal by retiring it and creating another draft from the current revision.

| Request under `/{family}/drafts` | Behavior |
| --- | --- |
| `GET /` or `GET /{id}` | Inspect scoped drafts, installed revision and lifecycle status. The list accepts `page` and `size`. Allocation, wave release, picking and automation draft lists require `code`. Use the strategy or release code, pick location ID or controller ID, respectively. |
| `POST /` | Create a draft using the latest native publication as `If-Match`. Use `"0"` for an initial publication or the original adapter revision. Include the location or controller ID as `code` for picking and automation. Send the existing domain write fields and zone rules where applicable. Automation drafts contain only intervals and deadlines. |
| `POST /{id}/validate` | Check the candidate against its recorded base and the domain requirements. |
| `POST /{id}/activate` | Publish through the native domain service in the same transaction as the draft transition and its audit. |
| `POST /{id}/retire` | Withdraw a draft or validated proposal. A published version is retained and reads as retired when a newer native revision supersedes it. |

Transitions use the draft's own version as `If-Match`. Creation and transitions require the management grant in both Administration and the policy's domain. A stale base revision stops validation or activation. Open or closed trailer loads stop shipping and outbound activation through the same warehouse lock and guard used for direct publication. An open receipt keeps its pinned policy revision. A new inventory approval threshold applies to new requests and preserves the approval requirement on an existing pending adjustment.

Allocation strategies and wave release policies track the installed revision independently by policy code. Draft activation rejects the selected code while a wave is planning, planned, releasing or held from a planned state. The operator can release the wave with its original revisions and then activate the draft. Released waves and reservations retain the revisions selected when they were released. The direct Wave configuration API keeps its existing stale-plan checks.

Putaway activation publishes under a new strategy code and retires the previous active strategy in the same transaction. Open assignments must finish or be released first because confirmation rechecks the destination using the active strategy. Revision numbers track publications even if the latest strategy is retired through its native endpoint. V79 assigns the preexisting strategies their publication order per warehouse and protects those revision numbers from runtime updates. The editor loads existing zone rules through `GET /PUTAWAY/{id}/rules` under the scoped policies path.

Picking-location activation waits for plans that considered the location and for planned replenishment to that destination. Automation timing activation waits for the controller to disconnect and for pending and uncertain commands to be resolved. Identity, state and service-account assignments continue to use the controller registration workflow. The same warehouse lock used by the native workflows protects validation at activation.

## Administration workspace

Open **Administration** and select an authorized warehouse. **Effective configuration** shows inherited values, local revisions and the publishing form for authorized operators. **Policy history** shows published versions and supports draft creation, validation, activation and withdrawal. Enter the policy code, pick location ID or controller ID for the corresponding keyed policy. The allocation and putaway editors load the latest published zone rules as the starting point for a new draft. Open a draft to review its inputs, base revision and correlation ID before choosing an action. **Maintenance status** shows the warehouse's Console records. **System and database health** requires the global operations grant and shows aggregate API, connection-pool, lock and index evidence. Access management and audit history open the existing secured workspaces.

In **User administration**, open **Manage grants** and search for a role by name or code. The results are paginated. Each option shows the role code and scope, which helps distinguish roles with the same display name.

Copilot can read effective operational settings, policy revisions, maintenance windows and aggregate instance health. These are fixed read-only tools. Policy questions require a named family, such as **Show shipping policy history**. Its link opens the corresponding family in Administration. The policy read requires both the administration grant and the domain read grant. Instance evidence requires the global `operations.instance.read` grant regardless of the selected Copilot warehouse. [Copilot operations tools](copilot.md)
