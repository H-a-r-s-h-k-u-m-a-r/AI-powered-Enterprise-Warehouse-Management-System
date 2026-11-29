CREATE SCHEMA recovery;
REVOKE ALL ON SCHEMA recovery FROM PUBLIC;
GRANT USAGE ON SCHEMA recovery TO warehouse_runtime;

CREATE TABLE recovery.action_registry (
    code varchar(40) PRIMARY KEY,
    domain varchar(16) NOT NULL CHECK (domain IN ('CONSOLE','INTEGRATOR','WBA')),
    target_kind varchar(30) NOT NULL,
    read_permission varchar(80) NOT NULL REFERENCES iam.permission_master(code),
    write_permission varchar(80) NOT NULL REFERENCES iam.permission_master(code),
    minimum_risk smallint NOT NULL CHECK (minimum_risk BETWEEN 1 AND 5),
    timeout_seconds smallint NOT NULL CHECK (timeout_seconds BETWEEN 1 AND 30)
);
INSERT INTO recovery.action_registry VALUES
  ('RETRY_JOB','CONSOLE','JOB_EXECUTION','console.read','console.job.recover',2,15),
  ('RETRY_INTEGRATION_MESSAGE','INTEGRATOR','INTEGRATION_MESSAGE','integration.read','integration.replay',3,15),
  ('REPLAY_SHIPMENT_DELIVERY','INTEGRATOR','SHIPMENT_DELIVERY','integration.read','integration.replay',3,15),
  ('REPLAN_WAVE','WBA','WAVE','wave.read','wave.plan',1,15);

CREATE TABLE recovery.policy (
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    action varchar(40) NOT NULL REFERENCES recovery.action_registry(code),
    revision int NOT NULL CHECK (revision>0),
    risk smallint NOT NULL CHECK (risk BETWEEN 1 AND 5),
    approval_seconds integer NOT NULL CHECK (approval_seconds BETWEEN 30 AND 1800),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    reason varchar(280) NOT NULL CHECK (btrim(reason)<>''),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id,warehouse_id,action,revision),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES workbench.warehouse_scope(tenant_id,warehouse_id)
);

CREATE TABLE recovery.request (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    incident_id bigint NOT NULL,
    investigation_id bigint NOT NULL,
    requester_id bigint NOT NULL REFERENCES iam.user_profile(id),
    revision int NOT NULL CHECK (revision>0),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    status varchar(24) NOT NULL CHECK (status IN ('DRAFT','SUBMITTED','APPROVED','REJECTED','REVISION_REQUIRED','CANCELLED',
        'REVOKED','EXPIRED','RUNNING','EXECUTED','FAILED','PARTIAL','OUTCOME_UNKNOWN','VERIFIED','UNRESOLVED','INSUFFICIENT_EVIDENCE')),
    next_step smallint NOT NULL DEFAULT 1 CHECK (next_step BETWEEN 1 AND 4),
    claim uuid,
    lease_until timestamptz,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    correlation_id uuid NOT NULL,
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,id,investigation_id),
    FOREIGN KEY (tenant_id,warehouse_id,incident_id,investigation_id)
        REFERENCES support.investigation(tenant_id,warehouse_id,incident_id,id),
    CHECK ((claim IS NULL)=(lease_until IS NULL)),
    CHECK ((status='RUNNING')=(claim IS NOT NULL))
);
CREATE INDEX recovery_request_list ON recovery.request(tenant_id,warehouse_id,status,id DESC);

CREATE TABLE recovery.suggestion (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    investigation_id bigint NOT NULL,
    evidence_id bigint NOT NULL,
    action varchar(40) NOT NULL REFERENCES recovery.action_registry(code),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    model varchar(80) NOT NULL,
    prompt_revision varchar(56) NOT NULL,
    latency_ms int NOT NULL CHECK (latency_ms>=0),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,investigation_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,investigation_id,evidence_id)
        REFERENCES support.evidence(tenant_id,warehouse_id,investigation_id,id)
);

CREATE TABLE recovery.plan (
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    request_id bigint NOT NULL,
    investigation_id bigint NOT NULL,
    revision int NOT NULL CHECK (revision>0),
    digest char(64) NOT NULL CHECK (digest ~ '^[a-f0-9]{64}$'),
    rationale varchar(280) NOT NULL CHECK (btrim(rationale)<>''),
    risk smallint NOT NULL CHECK (risk BETWEEN 1 AND 5),
    approval_seconds int NOT NULL CHECK (approval_seconds BETWEEN 30 AND 1800),
    suggestion_id bigint,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id,warehouse_id,request_id,revision),
    UNIQUE (tenant_id,warehouse_id,request_id,revision,investigation_id),
    UNIQUE (tenant_id,warehouse_id,request_id,revision,digest),
    FOREIGN KEY (tenant_id,warehouse_id,request_id,investigation_id)
        REFERENCES recovery.request(tenant_id,warehouse_id,id,investigation_id),
    FOREIGN KEY (tenant_id,warehouse_id,investigation_id,suggestion_id)
        REFERENCES recovery.suggestion(tenant_id,warehouse_id,investigation_id,id)
);

CREATE TABLE recovery.plan_step (
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    request_id bigint NOT NULL,
    investigation_id bigint NOT NULL,
    revision int NOT NULL,
    sequence smallint NOT NULL CHECK (sequence BETWEEN 1 AND 3),
    action varchar(40) NOT NULL REFERENCES recovery.action_registry(code),
    evidence_id bigint NOT NULL,
    target_id bigint NOT NULL CHECK (target_id>0),
    target_version bigint NOT NULL CHECK (target_version>=0),
    policy_revision int NOT NULL CHECK (policy_revision>=0),
    before_state jsonb NOT NULL CHECK (jsonb_typeof(before_state)='object' AND pg_column_size(before_state)<=4096),
    idempotency_key uuid NOT NULL UNIQUE,
    PRIMARY KEY (tenant_id,warehouse_id,request_id,revision,sequence),
    UNIQUE (tenant_id,warehouse_id,request_id,revision,action,target_id),
    FOREIGN KEY (tenant_id,warehouse_id,request_id,revision,investigation_id)
        REFERENCES recovery.plan(tenant_id,warehouse_id,request_id,revision,investigation_id),
    FOREIGN KEY (tenant_id,warehouse_id,investigation_id,evidence_id)
        REFERENCES support.evidence(tenant_id,warehouse_id,investigation_id,id)
);

CREATE TABLE recovery.approval (
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    request_id bigint NOT NULL,
    revision int NOT NULL,
    digest char(64) NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    reason varchar(280) NOT NULL CHECK (btrim(reason)<>''),
    approved_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    expires_at timestamptz NOT NULL CHECK (expires_at>approved_at),
    correlation_id uuid NOT NULL,
    PRIMARY KEY (tenant_id,warehouse_id,request_id,revision),
    FOREIGN KEY (tenant_id,warehouse_id,request_id,revision,digest)
        REFERENCES recovery.plan(tenant_id,warehouse_id,request_id,revision,digest)
);

CREATE TABLE recovery.attempt (
    id uuid PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    request_id bigint NOT NULL,
    revision int NOT NULL,
    sequence smallint NOT NULL,
    executor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    started_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,request_id,revision,sequence,id),
    FOREIGN KEY (tenant_id,warehouse_id,request_id,revision,sequence)
        REFERENCES recovery.plan_step(tenant_id,warehouse_id,request_id,revision,sequence),
    FOREIGN KEY (tenant_id,warehouse_id,request_id,revision)
        REFERENCES recovery.approval(tenant_id,warehouse_id,request_id,revision)
);

CREATE TABLE recovery.receipt (
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    request_id bigint NOT NULL,
    revision int NOT NULL,
    sequence smallint NOT NULL,
    attempt_id uuid NOT NULL,
    result jsonb NOT NULL CHECK (jsonb_typeof(result)='object' AND pg_column_size(result)<=4096),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id,warehouse_id,request_id,revision,sequence),
    FOREIGN KEY (tenant_id,warehouse_id,request_id,revision,sequence,attempt_id)
        REFERENCES recovery.attempt(tenant_id,warehouse_id,request_id,revision,sequence,id)
);

CREATE TABLE recovery.verification (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    request_id bigint NOT NULL,
    revision int NOT NULL,
    sequence smallint NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    outcome varchar(24) NOT NULL CHECK (outcome IN ('VERIFIED','UNRESOLVED','INSUFFICIENT_EVIDENCE')),
    after_state jsonb NOT NULL CHECK (jsonb_typeof(after_state)='object' AND pg_column_size(after_state)<=4096),
    correlation_id uuid NOT NULL,
    verified_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id,request_id,revision,sequence)
        REFERENCES recovery.receipt(tenant_id,warehouse_id,request_id,revision,sequence)
);

CREATE TABLE recovery.history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    request_id bigint NOT NULL,
    revision int NOT NULL,
    action varchar(32) NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    detail jsonb NOT NULL DEFAULT '{}' CHECK (jsonb_typeof(detail)='object' AND pg_column_size(detail)<=4096),
    correlation_id uuid NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id,request_id,revision) REFERENCES recovery.plan(tenant_id,warehouse_id,request_id,revision)
);
CREATE INDEX recovery_history_request ON recovery.history(tenant_id,warehouse_id,request_id,id DESC);

INSERT INTO iam.permission_master(code,name,global_only) VALUES
    ('recovery.read','Read scoped recovery requests and action catalogue',false),
    ('recovery.create','Prepare and submit recovery plans',false),
    ('recovery.approve','Approve a recovery plan',false),
    ('recovery.reject','Reject or request revision of a recovery plan',false),
    ('recovery.execute','Execute an approved recovery step',false),
    ('recovery.verify','Verify or reconcile recovery outcomes',false),
    ('recovery.cancel','Cancel or revoke recovery approval',false),
    ('recovery.audit','Inspect recovery audit and attempts',false),
    ('recovery.policy','Publish scoped recovery policy revisions',false);

INSERT INTO iam.role_permission(role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE p.code LIKE 'recovery.%' AND r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN','WAREHOUSE_MANAGER')
ON CONFLICT DO NOTHING;

GRANT SELECT ON ALL TABLES IN SCHEMA recovery TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA recovery TO warehouse_runtime;
GRANT INSERT ON recovery.policy,recovery.request,recovery.plan,recovery.plan_step,recovery.approval,recovery.attempt,
    recovery.receipt,recovery.verification,recovery.history,recovery.suggestion TO warehouse_runtime;
GRANT UPDATE (revision,version,status,next_step,claim,lease_until) ON recovery.request TO warehouse_runtime;
