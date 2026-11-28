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

## API and permissions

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

An individual business tool requires `ai.tools.read` and the source permission. Knowledge uses its own read permission. An action proposal also requires `ai.propose` and the underlying mutation's permission. The gateway issues GET requests to fixed local warehouse routes, forwards the operator JWT only to the same Spring server, and sends the engine a separate internal bearer. The engine receives neither the JWT nor raw tool or knowledge results.

Limit each turn to one tool and five evidence records. The Python request limit is 8 KiB. Spring caps each response it reads at 96 KiB and waits up to 8.8 seconds for the engine or 2.5 seconds for a business GET. The Python graph has an eight-second deadline and a fixed recursion limit. Spring accepts one active turn per conversation, up to ten turns per minute per operator per warehouse and up to fifty active conversations per operator per warehouse. A repeated request key returns the stored reply with current permission checks. Changing inputs for the same key returns a conflict.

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

Use the [Python workspace setup](../ai-engine/README.md) to start a loopback engine. Local mode uses deterministic routing, including entity extraction, approved tool selection, navigation proposals and focused clarification. The optional Gemini call sends only a fixed intent and tool enum as a structured classification check. Warehouse data, question text, IDs and SOPs stay local. The gateway independently validates and applies the local plan. The adapter validates structured JSON, bounds the output and maps timeout, rate limit, invalid selection and provider failures to stable codes.

Automated provider checks inject test-only deterministic fixtures and HTTP transports. A live Gemini result requires separate verification with an authorized sandbox model and the approved static labels. Capability 20 remains partial until the live check passes or the acceptance scope is explicitly revised. Copilot does not assign predictive risk scores or execute recovery, SQL or warehouse commands.
