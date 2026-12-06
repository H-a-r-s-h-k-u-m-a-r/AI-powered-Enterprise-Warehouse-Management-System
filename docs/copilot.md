# WarehouseOS Copilot

Copilot uses the existing Keycloak session and operating warehouse scope. A local Spring gateway stores each turn and invokes at most one warehouse read. A loopback FastAPI process builds the typed intent plan with Pydantic, LangChain Core prompt templating and a two-node LangGraph. Spring independently admits tool arguments and links, performs the read and renders a deterministic evidence summary.

## Operating flow

Open **AI Copilot** in the application header, select a permitted warehouse and send a question. **Open wave planning** returns a navigation link. **Show orders for route R101** searches the exact route. **Show today's integration errors** applies the configured warehouse time zone and dead-letter filter. **Find SOP cycle counting** searches published documents. Action proposals link to a human-operated review page after checking the matching business reference and permission.

The panel stays open when following internal workspace links. Wave Execution Monitor, Inventory Reconciliation, Picking Workbench, shipment and load details, Job Execution Monitor, Integrator transaction lists and Health Check Dashboard support explicit **Analyze this view**. The gateway checks the context route against the current warehouse grant and reuses eligible contextual results for 25 seconds in the same conversation. Use a numeric record reference prefixed with `#` where the tool supports detail lookup.

| Evidence type | Source |
| --- | --- |
| Verified facts | Scalar field projections from the existing operational API under the operator's signed identity |
| Deterministic finding | Registered reconciliation, picking, shipping, health or alert evidence |
| Knowledge citation | Latest published, authorized document with source reference, revision and section |
| Unknown or clarification | Missing evidence, an unsupported question, or a failed or unauthorized source |
| Proposed action | Review-only operation, target, needed permission, effect and link to the human workspace |

The route registry covers WBA, Console, Integrator and RF. Links contain server-built `tenant` and `warehouse` parameters. When applicable, add `record`, `q`, `route`, `status`, `from` and `through`. `OUTBOUND_WAVE_PLANNER` uses `/outbound/waves/planner`. The browser also checks that the server link belongs to a known route and the current Copilot warehouse.

**Find database metadata for diagnostics.inventory_positions** looks up an approved projection. **Find diagnostic query templates** lists warehouse diagnostics within the current grants. V56 registers `WORKBENCH_METADATA` and `WORKBENCH_TEMPLATES`. `AI_SQL_WORKBENCH` and `DATABASE_EXPLORER` open the scoped workspaces. Follow the link to review a SQL proposal, validate it, run the approved read, or ask Gemini to interpret an owned result. [SQL Workbench and Database Explorer](workbench.md)

## API and permissions

Use **Open AI Support Engineer**, **Search incidents**, **Incident findings #123**, **Find runbooks**, or **Report an incident**. Support permissions gate these routes and tools separately. Creating an incident or starting an investigation requires an explicit submission in the support workspace. [AI Support Engineer](support.md)

Use **Prepare a recovery proposal for incident #123**, **Explain recovery approval requirements**, **Recovery verification #123**, or **Open pending approvals**. Copilot can open the scoped workspace or read its registered projections. Operators approve and confirm a pinned revision in the Recovery Control Center. [Authorized incident recovery](recovery.md)

Use **Open AI Intelligence**, **Demand forecast #123**, **Explain inventory shortage risk**, **Compare optimization scenarios**, or **Explain model limitations**. The registered tools read stored warehouse-scoped results and link to their evidence in the Intelligence workspace. [Predictive evidence and model lifecycle](intelligence.md)

V75 registers four read-only operations tools. The warehouse settings read returns two operational setting values with their scope source and revision. Policy reads require a registered family and report revision and current status. Maintenance reads show scheduled windows and active status. The global system health read reports bounded PostgreSQL catalog, visible lock waits, pool and HTTP metrics. Index validity describes catalog state and the database runtime login limits which transactions and waits the read can observe.

| Example question | Registered tool | Required source permission |
| --- | --- | --- |
| Inspect effective configuration | `OPERATIONS_CONFIGURATION` | Scoped `administration.config.read` |
| Show shipping policy history | `BUSINESS_POLICY_HISTORY` | Scoped `administration.config.read` and the policy family's domain read permission |
| Show scheduled maintenance windows | `MAINTENANCE_STATUS` | Scoped `console.read` |
| Show database index health and lock contention | `INSTANCE_OPERATIONS_HEALTH` | Global `operations.instance.read` |

The operations tools still require `ai.tools.read` in the selected conversation's warehouse. The browser exposes the returned navigation links and Spring rechecks the underlying permissions. Copilot declines requests to change settings, grant privileges, terminate sessions, rebuild indexes or restart services. Use the existing database and application incident categories in AI Support Engineer to investigate actual evidence through authorized templates. [Production operations](production-operations.md)

All inventory and execution reads use existing domain authorization. A valid Keycloak token and persisted IAM scope are required. Warehouse routes below use `/api/v1/copilot/tenants/{tenant}/warehouses/{warehouse}`. `GET /api/v1/copilot/warehouses` lists warehouses visible through AI grants.

| Route and method | Permission or behavior |
| --- | --- |
| `GET, POST /conversations` | `ai.copilot.use` and `ai.conversation.manage`. Read only the operator's conversations, or create with a title |
| `GET, POST /conversations/{id}/messages` | Same grants plus ownership. GET paginates newest first. POST requires a UUID `key` and up to 1,200 characters of `message`, with optional registered `route`, numeric `reference`, validated `code`, `insight` and `external` |
| `DELETE /conversations/{id}` | Owner and current `If-Match` revision. Removes message content and retained evidence values |
| `POST /conversations/{id}/requests/{request}/feedback` | Owner can record `HELPFUL` or `UNHELPFUL` on a completed turn |
| `GET /tools` | `ai.copilot.use`. Returns matching registry metadata for currently allowed tools |
| `GET, PUT /model` | Read with `ai.copilot.use`; publish a configuration revision with `ai.configure` and `If-Match`. Initial revision is 0 |
| `GET /audit` | `ai.audit.read`. Paginated correlation, actor, provider, latency, prompt, tool status and rating metadata |
| `POST /retention` | `ai.configure`. Erases content in up to 50 expired conversations |
| `GET, PUT /knowledge/documents` | `ai.knowledge.read` for listing, `ai.knowledge.manage` for publication. Supply code, title, visibility, source, content and current `If-Match`. Use revision 0 for a new document |
| `DELETE /knowledge/documents/{id}` | `ai.knowledge.manage` and the current `If-Match`. Deactivates publication and removes its excerpts from subsequent Copilot history reads |
| `GET /knowledge/search?q=…` | `ai.knowledge.read`. Returns at most five approved passages |

An individual business tool requires `ai.tools.read` and the source permission. Knowledge uses its own read permission. An action proposal also requires `ai.propose` and the underlying mutation's permission. The gateway issues GET requests to fixed local application routes, forwards the operator JWT only to the same Spring server, and sends the engine a separate internal bearer. The engine receives neither the JWT nor raw tool or knowledge results.

Limit each turn to one tool and five evidence records. The Python request limit is 8 KiB. Spring caps each response it reads at 96 KiB. It waits up to 8.8 seconds for local planning, 12.8 seconds for an opted-in Gemini turn and 2.5 seconds for a business GET. The Python graph has a fixed recursion limit and deadlines of eight seconds for local planning and 12 seconds for Gemini. The Gemini adapter reuses a bounded connection pool with a two-second connect timeout and a ten-second read timeout. Spring accepts one active turn per conversation, up to ten turns per minute per operator per warehouse and up to fifty active conversations per operator per warehouse. A repeated request key returns the stored reply with current permission checks. Changing inputs for the same key returns a conflict.

## Data dictionary

V52 adds the `ai` and `knowledge` schemas and scoped permissions. V53 registers the approved reads and adds the scoped erasure routine. V54 limits updates to evidence and message values to the erasure routine. Earlier migrations retain their existing checksums.

| Tables | Responsibilities |
| --- | --- |
| `ai.conversation`, `ai.request_context`, `ai.message` | Warehouse, owner, optimistic revision and expiry, normalized context and local date, UUID request fingerprint and correlation, sanitized chat and structured reply |
| `ai.model_configuration`, `ai.prompt_version` | Scoped provider policy revisions and static prompt identity |
| `ai.tool_definition`, `ai.tool_execution`, `ai.response_evidence` | Approved tools and permissions, execution timing, status and evidence reference and projected values |
| `ai.action_proposal`, `ai.feedback`, `ai.usage_record`, `ai.evaluation_result` | Review-only target and permission, operator rating, provider and token usage, reserved storage for offline evaluation imports |
| `knowledge.document`, `knowledge.document_version`, `knowledge.chunk` | Access class and active status, immutable revision and source, indexed normalized text |
| `knowledge.embedding_metadata`, `knowledge.retrieval_history` | Reserved embedding metadata and per-turn references to retrieved chunks |

Conversations expire after 30 days. The owner can erase a conversation earlier. Expired conversations are hidden immediately and an authorized operator runs bounded erasure batches. Audit metadata and business references remain available for support. Reopening history rechecks current grants and document activity. PostgreSQL English full-text search ranks latest document revisions and keeps administrator-only documents separate. Document text is displayed as text and never enters the intent graph. Browser text search displays citations without creating a Copilot turn.

## Model selection and provider verification

The loopback engine uses deterministic routing for entity extraction, tool selection, navigation and focused clarification. Gemini verifies the fixed intent and tool labels selected locally. Gemini receives those labels and fixed instructions. Warehouse data, operator questions, record IDs, tokens and SOPs stay local. Spring independently validates tool arguments, the operator's current access and warehouse scope before it applies the plan. Action proposals remain review-only. The engine disables LangSmith tracing for each turn.

### Windows configuration

| Process variable | Value and scope |
| --- | --- |
| `WAREHOUSE_COPILOT_GEMINI_KEY` | Gemini Developer API key for the authorized sandbox. Set it in the Python launch terminal. |
| `WAREHOUSE_COPILOT_GEMINI_MODEL` | Plain Gemini model code, for example `gemini-3.1-flash-lite`. The model must support text structured output on `generateContent` and be available to the sandbox. |
| `WAREHOUSE_COPILOT_GEMINI_ENABLED` | Exact value `true` opts the Python process in. |
| `WAREHOUSE_COPILOT_INTERNAL_TOKEN` | Separate loopback bearer shared with Spring when running the service. The standalone smoke command generates its own. |
| `WAREHOUSE_COPILOT_ENGINE_PORT` | Shared local port for Java and the running Python service. Default `8093`. |

Google lists `gemini-3.1-flash-lite` as stable and supporting structured outputs. WarehouseOS uses minimal thinking for that model and caps output at 256 tokens. Create or select a key restricted to the Gemini API in your sandbox. [Google model reference](https://aistudio.google.com/docs/models/gemini-3.1-flash-lite) · [Gemini API keys](https://aistudio.google.com/docs/api-key) · [GenerateContent API](https://aistudio.google.com/api-reference/generate-content)

Run this in a dedicated PowerShell terminal from the repository root. Enter the key in the masked local prompt.

```powershell
Set-Location ai-engine
$sandboxKey = Read-Host -Prompt 'Gemini sandbox API key' -AsSecureString
try {
    $env:WAREHOUSE_COPILOT_GEMINI_KEY = [System.Net.NetworkCredential]::new('', $sandboxKey).Password
    $env:WAREHOUSE_COPILOT_GEMINI_MODEL = 'gemini-3.1-flash-lite'
    $env:WAREHOUSE_COPILOT_GEMINI_ENABLED = 'true'
    & .\.venv\Scripts\python.exe -m warehouse_copilot.provider_acceptance
} finally {
    Remove-Item Env:WAREHOUSE_COPILOT_GEMINI_KEY,Env:WAREHOUSE_COPILOT_GEMINI_MODEL,Env:WAREHOUSE_COPILOT_GEMINI_ENABLED -ErrorAction SilentlyContinue
    $sandboxKey.Dispose()
}
```

For handoff between independently launched terminals, Windows can store the secure string encrypted for the current user and machine. Enter the following at a local prompt. Keep the encrypted file in the user-local application directory outside the Git workspace. A one-off smoke run can use the prompt above.

```powershell
$settingsDir = Join-Path $env:LOCALAPPDATA 'WarehouseOS'
New-Item -ItemType Directory -Force -Path $settingsDir | Out-Null
$keyFile = Join-Path $settingsDir 'gemini-sandbox.dpapi'
if (!(Test-Path -LiteralPath $keyFile)) {
    Read-Host -Prompt 'Gemini sandbox API key' -AsSecureString |
        ConvertFrom-SecureString | Set-Content -LiteralPath $keyFile -Encoding ascii
}
```

To use that file in a dedicated Python launch shell, load the secure string with `$sandboxKey = (Get-Content -Raw -LiteralPath $keyFile).Trim() | ConvertTo-SecureString` and use the same `try/finally` block. Keep the provider key out of command arguments, source files, browser and Java environments, and Spring configuration. Python sends it in the HTTPS `x-goog-api-key` header. Error responses, stdout and audit rows contain bounded result codes and metadata.

For the [running service](../ai-engine/README.md), a warehouse operator with `ai.configure` enables the warehouse policy via `PUT /model` with the current `If-Match` and `{"provider":"GEMINI","allowExternalClassification":true}`. Operators choose **Check intent labels with Gemini** in the Copilot panel for an individual turn. The standalone smoke exercises the adapter without changing warehouse policy.

### Acceptance and failure codes

The command uses the production provider adapter and nine synthetic requests. Seven requests check fixed labels for Wave Planner navigation, inventory, failed jobs, shipment, integration, Knowledge Center and a review-only proposal. Ambiguous and unauthorized requests are resolved locally without invoking the provider. The command reports the requested model, intent and tool labels, and elapsed milliseconds for each case, including local planning and time spent waiting for Gemini where applicable. The two-second pause between provider cases is excluded from those timings. It checks all scenarios before returning. Missing configuration exits with code 2. Any failed case produces exit code 1. Successful output requires live calls for all seven provider cases.

The signed gateway acceptance test also supports real provider verification on the isolated PostgreSQL test database. Start the loopback engine with an authorized sandbox key, then set `WAREHOUSE_TEST_COPILOT_GEMINI_MODEL` to the same model in the Maven test shell. Supply the engine port and shared internal bearer there. The fixture checks audited provider metadata, scoped navigation, cross-tenant and cross-warehouse refusal, denied evidence and blocked proposals after valid model responses. The normal local suite exercises the same permissions with deterministic routing and verifies the unconfigured-provider error.

For authenticated Edge, set `WAREHOUSE_E2E_COPILOT=true` and `WAREHOUSE_E2E_COPILOT_GEMINI_MODEL` to the active model in the browser test shell. The receipt-through-dispatch case enables external classification only for its isolated warehouse fixture and checks that the browser's explicit opt-in returns a review-only proposal with the live model identifier.

| Code | Meaning |
| --- | --- |
| `PROVIDER_UNCONFIGURED` | The Python process lacks the enabled key/model configuration. |
| `PROVIDER_AUTH_REJECTED` | Google returned HTTP 401 or 403. Check authorization and sandbox restrictions. |
| `PROVIDER_MODEL_UNAVAILABLE` | Google returned HTTP 404 for the selected model request. |
| `PROVIDER_REQUEST_REJECTED` | Google returned HTTP 400. Check model support and adapter compatibility. |
| `PROVIDER_TIMEOUT`, `PROVIDER_RATE_LIMIT`, `PROVIDER_UNAVAILABLE` | The request reached its deadline, Google returned 429, or the upstream request failed. |
| `PROVIDER_INVALID_OUTPUT`, `PROVIDER_UNAPPROVED_SELECTION`, `PROVIDER_OUTPUT_LIMIT` | The output violated the schema, disagreed with the approved local labels, or exceeded the body cap. |

Pytest injects HTTP fixtures to cover malformed responses and controlled provider errors. Live acceptance means the synthetic smoke and signed gateway checks ran against the configured model. Record real-provider results separately from those fixtures. See the [verification ledger](../DEVELOPMENT_STATUS.md).
