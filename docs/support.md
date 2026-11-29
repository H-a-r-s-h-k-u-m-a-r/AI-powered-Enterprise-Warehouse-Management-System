# AI Support Engineer

Completed investigations can open the Recovery Control Center when the signed operator has recovery grants. The recovery record carries its own immutable plan and approval. Investigators use the separate incident verification and closure flow for the original symptom. [Recovery Control Center](recovery.md)

Open **AI Support Engineer** and select an authorized warehouse. Incidents can come from a user report, a Copilot link, a Console alert, a Console operational finding or a failed Integrator transaction. The operator reviews and submits the record. Alert, finding and message references are scoped to the requester and deduplicated by warehouse and source. A typed affected record requires the source domain's current grant. Free-text classification offers candidates and asks for a typed reference when the available identifiers are ambiguous. `today` and `yesterday` use the warehouse policy time zone.

## Workflow and execution model

1. Create, categorize and triage the incident. The list offers title search, status and category filters, and server-side pagination. Incident comments and transitions append to its timeline.
2. Select **Plan investigation**. The plan freezes a revision with the required permissions, registered checks, and a 60-second cumulative execution budget. When an affected ID is missing, the plan can collect warehouse context. The evidence identifies warehouse-level context separately from an exact target match.
3. Select **Run next check**. The server accepts the current sequence, leases it for 25 seconds, and commits the result using the matching lease. Successful and unsuccessful steps persist. A new request can reclaim an expired lease. Cancel clears the lease and rejects late results. An in-flight bounded read can finish without attaching further incident evidence.
4. Inspect facts, partial results, root cause, alternative hypotheses, impact, related publications, and the review-only resolution checklist. Scope or source denial leaves earlier steps available. Evidence timestamps distinguish record creation, execution, acknowledgement and observation.
5. After a separately authorized operator completes a manual procedure, record the action. Plan a read-only verification against the prior investigation. The result is resolved, unresolved or insufficient evidence. A resolved incident still requires a separate scope-checked closure. Reopening preserves the original timeline and investigation revisions.

The existing Copilot LangGraph remains useful for its short, in-process, typed intent route. The incident service uses a persisted Spring/PostgreSQL state machine because each step must use the operator's current identity and scopes, persist independently, and survive process restarts. There is no second graph checkpoint store or background identity with access to all warehouses. A revision contains at most eight steps, and registered source reads, SQL queries and model calls have their own bounded deadlines.

## Data dictionary

| Tables | Responsibilities |
| --- | --- |
| `support.category`, `support.incident` | Seventeen incident categories, severity, title, masked report, typed source, affected record, time window, assignment, status and optimistic version. The scope foreign key links to the existing facility-backed workbench scope. |
| `support.timeline` | Append-only operator comments, status transitions, assignments, plan and step history, feedback, and server-generated correlations. Existing audit tables retain mutation summaries and security denials. |
| `support.investigation`, `support.investigation_step` | Versioned serial plans, purpose, prior verification baseline, current sequence, lease, budget, outcomes and timestamps. |
| `support.evidence` | Source kind, typed reference, scoped permission, observation state, exact timestamps, source correlation, restricted workbench validation/execution references, knowledge references and bounded structured facts. |
| `support.assessment`, `support.assessment_evidence` | Deterministic or structured model findings, confidence category, prompt/model timing metadata and evidence links marked supports, contradicts or context. |
| `support.investigation_report` | Verified impact counters, scoped review-only procedure, checklist, and read-only verification outcome. |
| `support.article`, `support.feedback` | Immutable published or retired revisions for known errors and runbooks. Engineer feedback references the exact investigation or article revision. |

V59 establishes scoped incident data and grants. V60 adds append-only feedback. V61 registers the four new Copilot reads. V62 adds bounded evidence redaction. The signed workbench audit remains authoritative for approved diagnostic SQL execution. Incidents retain references to it while that audit entry exists. Source modules retain ownership of inventory, task, shipment, scheduler and integration state.

## Diagnostics and security

- Automatic SQL is limited to the existing registered templates. Spring adds approved, bound filters when the source exposes a compatible typed ID and time field. The workbench independently validates the complete AST and binds the query to the actor, warehouse and scope revision. It enforces a PostgreSQL connection-specific scope lease through a restricted read-only login. Any new ad-hoc SQL follows the separate Workbench review and authorization flow.
- Registered reads use fixed scope predicates and small typed projections. They can follow actual references through operational records, allocations, reservations, task dependencies, confirmation records, attempts, acknowledgements, structured log codes and audit correlations. They do not read integration payloads, tokens, job arguments or unrestricted log text. Current grants govern both collection and later display. A lost source grant can hide an assessment or aggregate report when its underlying evidence becomes unavailable.
- `OBSERVED` means a row provided evidence. `NO_MATCH` means the bounded check produced no matching row. `UNAVAILABLE` means a source could not be collected. An empty result can reflect a narrow search or unavailable evidence. Sample counters are labeled separately from exact scoped aggregates and potential downstream impact.
- Confirmed rules are limited to explicit relationships. A blocked pick with an unfinished linked replenishment task, failed current verification with blocking codes, a confirmed shipment with a matching failed delivery, and a failed message with a matching latest validation attempt can establish the observed cause. Other symptoms remain qualified. Conflicting evidence keeps the conclusion unknown and cites the contradicting records. Resolution remains review-only.
- Gemini is optional on the assessment step and uses the existing warehouse provider policy and sandbox configuration. The model receives finite category and signal enums plus temporary ordinal references. User descriptions, document contents, operational result values and business identifiers stay local. Python and Spring validate the structured response independently. Only deterministic evidence can confirm a cause. Provider errors preserve deterministic findings and mark the investigation partial.
- Evidence facts are available for 90 days. `POST /retention` applies a bounded redaction batch to the current warehouse. The immutable incident and audit timeline survives retention. Publications are untrusted material for an engineer to review. No model result, source document or recommendation is an executable command.

## API and navigation

Warehouse routes use `/api/v1/support/tenants/{tenant}/warehouses/{warehouse}`. All require a signed Keycloak identity. Every route requires `support.read` plus the operation and source grants where applicable. Save conditional changes with a quoted `If-Match` version.

| Method and path | Permission or purpose |
| --- | --- |
| `GET /api/v1/support/warehouses` | Warehouse selection by `support.read` |
| `GET /categories`, `GET /incidents`, `GET /incidents/{id}`, `GET /incidents/{id}/timeline?after=…` | Scoped definitions, incident search, details and chronological history |
| `POST /classification`, `POST /incidents`, `POST /incidents/{id}/comments` | `support.create` and the applicable affected-record permissions |
| `GET /assignees`, `PUT /incidents/{id}/triage` | `support.assign` |
| `POST /incidents/{id}/status` | `support.assign` for escalation, `support.review` for recording a manual action, `support.close` for closure or reopening |
| `GET, POST /incidents/{id}/investigations` | Read plan history, or create with `support.investigate` and `support.evidence`. Use `verify=true` and `support.verify` for verification |
| `GET /incidents/{id}/investigations/{run}` | Current plan, step prerequisites, progress and outcome |
| `POST …/{run}/advance`, `POST …/{run}/cancel` | The run's execution permission plus `support.evidence`. Advance takes `sequence` and the explicit `useModel` flag |
| `GET …/{run}/evidence`, `GET /incidents/{id}/findings`, `POST …/{run}/feedback` | `support.evidence` with current source permissions on evidence |
| `GET /articles`, `GET /articles/summaries` | Scoped published procedures and their metadata |
| `PUT, DELETE /articles/{code}` | `support.known_error.publish` or `support.runbook.publish`. Create with version 0, then supply the current revision for edits or retirement |
| `POST /articles/{code}/{revision}/feedback`, `POST /retention` | Scoped publication feedback or bounded fact redaction with `support.review` |

Stable frontend IDs are `AI_SUPPORT_ENGINEER` at `/support`, `SUPPORT_INCIDENT_CREATE` at `/support/new`, `SUPPORT_INVESTIGATE` at `/support/investigate`, and `SUPPORT_KNOWLEDGE` at `/support/knowledge`. Links carry `tenant`, `warehouse`, and when applicable `record`. Copilot can search incidents, retrieve fresh findings, list published procedures, or link to an authorized form. Creating or starting an incident still requires a submission by the operator.

Run verification against `warehouse_os_test` with the existing Keycloak and Python launchers. `WAREHOUSE_E2E_SUPPORT=true` includes the authenticated support scenario. For the live synthetic acceptance, start Python with the authorized sandbox model and set `WAREHOUSE_TEST_SUPPORT_GEMINI_MODEL` to that identifier for the applicable signed backend tests. [Credential setup](copilot.md#windows-configuration) · [Development verification](../DEVELOPMENT_STATUS.md)
