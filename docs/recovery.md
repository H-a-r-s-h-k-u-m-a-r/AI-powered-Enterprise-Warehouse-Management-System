# Authorized incident recovery

Recovery Control Center is scoped to the selected Keycloak-authenticated warehouse. It starts from an observed fact in a completed or partial Phase 15 investigation. The requester chooses up to three ordered operations. Spring resolves the selected evidence to a typed business record, records the current revision and checks the registered preconditions. The investigation must remain active, and evidence must have been observed within one hour.

## Registered actions

| Action | Target and preconditions | Business effect | Verification |
| --- | --- | --- | --- |
| RETRY_JOB | Failed, timed-out, stale or misfired Console health check with an enabled, unheld definition, remaining attempts and no competing execution | Requeue the same job execution through Console | A new attempt succeeded on the same execution |
| RETRY_INTEGRATION_MESSAGE | Failed, retry-waiting or dead-letter Integrator message with a recoverable error | Requeue the original message and its pinned transaction, preserving external identity | A later attempt processed the original record |
| REPLAY_SHIPMENT_DELIVERY | Failed delivery of a confirmed shipment event, with an event-ID acknowledgement policy and existing physical deduction evidence | Requeue the same outbox delivery and external idempotency key through Integrator | A new attempt acknowledged the same event and shipment deductions remained unchanged |
| REPLAN_WAVE | Draft, planned or failed-plan wave without active allocations | Re-run Wave Planning against the selected unreleased demand | The receipt identifies the new active plan and allocation evidence remains clear |

The fixed registry belongs to the application and the migration owner. Unsupported Console handlers continue to use their original Console controls. Invalid original payloads require the Integrator's external correction workflow. Held jobs, inbound and outbound import retries, recounts, short-pick recovery, task assignment, load reopening and inventory holds remain in their original domains. They require additional typed evidence and operation-specific preconditions before registration. Adjustments retain independent Inventory approval. Shipment confirmation and physical stock mutations retain their original workflows. Recovery has no endpoint for arbitrary commands or SQL.

## Authorization, approval and policy

All requests require both recovery.read and support.read. Drafting requires recovery.create, support.evidence, visibility of the source evidence and the existing operation's read and write permissions. Audit requires recovery.audit. The business requirements remain independent: Console requires console.read and console.job.recover, Integrator requires integration.read and integration.replay, and Wave Planning requires wave.read and wave.plan. Dead-letter operations also require integration.dead_letter. Shipment delivery requires shipping.read. Security rechecks the signed identity and active persisted requester, reviewer and executor grants in the execution transaction.

| Risk | Rule |
| --- | --- |
| Low | Explicit approval and confirmation of the specific revision and step. Applies to registered wave replans by default. |
| Moderate | Authorized review with a recorded reason. Applies to registered Console retries by default. |
| High | Separate human requester and approver. Applies to Integrator retries and shipment replay by default. |
| Critical | Use the existing specialist workflow. |
| Prohibited | The action is blocked in the Recovery Control Center. |

Recovery policy revisions are per action and warehouse. The latest revision applies to new drafts. Publishing requires recovery.policy and If-Match for the current policy revision (default 0), and may raise the registered risk floor. A policy revision change invalidates the open approval's terms. Approval lasts 900 seconds by default and policies can specify 30 to 1800 seconds. Amendment, revocation, rejection, cancellation and expiry retain the earlier decisions. The immutable plan binds tenant, warehouse, incident, investigation, evidence, action, target, version, snapshot and policy to its revision and digest. A partial request retains committed receipts and requires review of a new plan for remaining work.

## Execution and verification

Spring persists an attempt and a 25-second lease while holding the scoped recovery request row. A second transaction holds the request, warehouse anchor and typed target, revalidates scope, evidence, policy, eligibility and approval, and executes the existing domain service. Short shared locks on the IAM grant tables prevent a concurrent grant edit from racing the final check. The 15-second transaction deadline and PostgreSQL lock and statement deadlines bound this unit of work. The service joins the existing business transaction, so the business effect, its domain audit, recovery receipt, request transition and recovery outbox event commit together. The two result event keys are recovery.step.executed and recovery.step.failed. Each carries the revision, step sequence, registered operation and attempt UUID. Integrator performs network delivery through its existing worker after the recovery transaction.

The step receipt's unique key is the scoped request, plan revision and step sequence. Repeat execution of a committed step returns the original receipt. A live competing claim gets a conflict. If the worker cannot determine the outcome, reconciliation locks the request and compares the receipt and the typed target. A missing receipt with an identical approved snapshot allows a fresh review. A changed or missing target is escalated. The system does not repeat an attempt automatically. An operation-specific follow-up or compensation requires independent domain authorization. Successfully queued work remains distinguishable from verified results.

A human verifier records after evidence and links a later Phase 15 Workbench-backed verification for the same investigation. A successful recovery step and a resolved original symptom are both required for VERIFIED. Missing evidence, conflicting outcomes or partial execution retain separate states. Closing the original incident remains a separate permissioned action in the AI Support Engineer workspace.

## REST and frontend

Use the scoped base path /api/v1/recovery/tenants/{tenant}/warehouses/{warehouse}.

| Method and resource | Contract |
| --- | --- |
| GET /catalogue | Fixed actions, risk floors, current policy versions, effects and verification requirements |
| PUT /policies/{action} | Current policy If-Match and body with risk, approvalSeconds and reason |
| GET /candidates?incident={id}&investigation={id} | Current eligible typed evidence and target revisions |
| POST /suggestions | incidentId and investigationId. Returns a validated suggestion or safe provider status |
| GET /requests | Paginated list with optional incident and status |
| POST /requests | incidentId, investigationId and draft containing reason, steps of action and evidenceId, and an optional suggestionId |
| GET /requests/{id} | Current plan, decisions, receipts, after checks and entity ETag |
| PUT /requests/{id} | Current If-Match and replacement draft |
| POST /requests/{id}/decision | Current If-Match and decision plus reason. Values SUBMIT, APPROVE, REJECT, REQUEST_REVISION, CANCEL, REVOKE and EXPIRE |
| POST /requests/{id}/execute | Exact plan revision, step sequence and explicit confirmed true |
| POST /requests/{id}/reconcile | Inspects expired or unknown attempts without repeating a mutation |
| POST /requests/{id}/verify | Records action-specific and incident verification evidence |
| GET /requests/{id}/audit | Bounded append-only status history and attempts |
| GET /summaries/status/{id}, /summaries/requirements | Bounded Copilot read projections |

Recovery Control Center uses the stable identifier RECOVERY_CONTROL_CENTER and route /support/recovery. The scoped URL accepts tenant, warehouse, record, incident and run. RECOVERY_APPROVALS opens /support/recovery/approvals. Copilot reads current status, verification and approval requirements, and can open the incident to prepare a proposal. It does not hold recovery write authority.

With an opted-in warehouse, Spring sends bounded candidate ordinals and action codes to the loopback Python engine. The engine and Spring independently require an exact action and ordinal from that input. Only Spring resolves evidence, permissions and parameters. Raw evidence, free-form symptoms, database keys and credentials stay out of the provider request. Provider failure leaves the deterministic catalogue and human planning available.

## Storage and operations

V63 adds the recovery schema and IAM permissions. Registry and policy rows describe trusted behavior. request contains the current pointer and lease. suggestion, plan, plan_step and approval retain approved inputs and participant decisions. attempt, receipt, verification and history retain execution and verification facts. Scoped database references connect these records to investigations and evidence. Runtime privileges allow appending immutable evidence and updating the request's current state. V64 registers two signed, read-only Copilot tools.

The recovery module runs in the existing local Java 21 and PostgreSQL configuration. Existing Keycloak and Python processes can run on loopback. Exact outbox acknowledgement relies on receiver idempotency. The local acceptance environment uses synthetic incidents and an isolated test database. See the verification ledger for current results and limitations.
