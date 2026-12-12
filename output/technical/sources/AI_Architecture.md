# AI Architecture

## Provider and orchestration
The browser sends a scoped request to Spring. Spring authorizes the session and sends an internal request to FastAPI. Supported intents use a fixed label vocabulary. The optional Gemini adapter classifies intent or explains approved evidence. Deterministic logic handles supported functions when the provider is unavailable. The public demo has external Gemini generation disabled.
@figure ai | The application controls authorization, data retrieval and recovery.

## Copilot and Knowledge
Registered tools identify navigable routes and bounded data reads. Knowledge retrieval uses versioned documents and recorded references. Evidence identifies where an answer came from. A provider response cannot register a tool, change warehouse scope or execute a command.
@figure copilot | Copilot navigates to the scoped Wave Planner from a synthetic query.

## SQL Workbench
Plans are validated against registered, read-only projections. Allowed execution is bounded by scope, row and time limits and a restricted database identity. The Workbench records the request and result context for debugging. The model cannot add an unrestricted SQL execution route.
@figure workbench-result | The validated shipment query returned one confirmed synthetic shipment.

## Support and recovery
Support collects bounded operational evidence, records assessments and presents limitations. An incident is distinct from a prediction or signal. Recovery uses an enabled registry, policy approval and verified preconditions. Approval and execution stay in the application transaction flow.
@figure support-evidence | A synthetic incident's stored evidence panel.

## Predictive intelligence
Chronologically separated synthetic data supports demand and comparative evaluation. Deterministic inventory and scheduling calculations are identified separately from model outputs. Model activation is controlled. Any recommendation is advisory. Production predictive effectiveness has no supporting field sample.
@figure intelligence-forecast | A versioned seasonal-mean forecast from synthetic observations, with interval columns.

## Security and configuration
Provision provider credentials outside Git and logs. Keep service authentication separate from the browser. The authoritative security boundaries, acceptance checks and latency evidence are described in docs/copilot.md, docs/workbench.md, docs/support.md, docs/recovery.md and docs/intelligence.md.
