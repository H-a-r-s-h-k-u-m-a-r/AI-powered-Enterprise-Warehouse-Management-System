CREATE SCHEMA support;
REVOKE ALL ON SCHEMA support FROM PUBLIC;
GRANT USAGE ON SCHEMA support TO warehouse_runtime;

CREATE TABLE support.category (
    code varchar(24) PRIMARY KEY,
    label varchar(80) NOT NULL
);
INSERT INTO support.category VALUES
    ('INBOUND','Inbound'),('RECEIVING','Receiving'),('PUTAWAY','Putaway'),
    ('INVENTORY','Inventory'),('OUTBOUND','Outbound'),('WAVE','Wave planning'),('ALLOCATION','Allocation'),
    ('REPLENISHMENT','Replenishment'),('PICKING','Picking'),('PACKING','Packing'),('SHIPPING','Shipping'),
    ('LOADING','Loading'),('YARD','Yard'),('SCHEDULER','Scheduler'),('INTEGRATOR','Integrator'),
    ('DATABASE','Database diagnostics'),('APPLICATION','Application health');

CREATE TABLE support.incident (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    category varchar(24) NOT NULL REFERENCES support.category(code),
    severity varchar(8) NOT NULL CHECK (severity IN ('LOW','MEDIUM','HIGH','CRITICAL')),
    title varchar(140) NOT NULL CHECK (length(trim(title))>0),
    description varchar(1500) NOT NULL CHECK (length(trim(description))>0),
    status varchar(24) NOT NULL DEFAULT 'OPEN' CHECK (status IN
        ('OPEN','INVESTIGATING','ESCALATED','WAITING_VERIFICATION','RESOLVED','CLOSED')),
    source_kind varchar(20) NOT NULL CHECK (source_kind IN ('MANUAL','COPILOT','ALERT','FINDING','INTEGRATION')),
    source_reference varchar(96),
    source_permission varchar(80) REFERENCES iam.permission_master(code),
    affected_kind varchar(30),
    affected_id bigint CHECK (affected_id>0),
    window_start timestamptz,
    window_end timestamptz,
    assignee_id bigint REFERENCES iam.user_profile(id),
    created_by bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES workbench.warehouse_scope(tenant_id,warehouse_id),
    CHECK ((affected_id IS NULL)=(affected_kind IS NULL)),
    CHECK ((source_reference IS NULL)=(source_permission IS NULL)),
    CHECK ((source_reference IS NULL)=(source_kind IN ('MANUAL','COPILOT'))),
    CHECK ((window_start IS NULL AND window_end IS NULL) OR
           (window_start IS NOT NULL AND window_end IS NOT NULL AND window_end>=window_start
            AND window_end<=window_start+interval '31 days'))
);
CREATE UNIQUE INDEX support_incident_source ON support.incident(tenant_id,warehouse_id,source_kind,source_reference)
    WHERE source_reference IS NOT NULL;
CREATE INDEX support_incident_list ON support.incident(tenant_id,warehouse_id,status,id DESC);

CREATE TABLE support.timeline (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    incident_id bigint NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    kind varchar(32) NOT NULL,
    correlation_id uuid NOT NULL,
    detail jsonb NOT NULL DEFAULT '{}' CHECK (jsonb_typeof(detail)='object'),
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id,incident_id) REFERENCES support.incident(tenant_id,warehouse_id,id)
);
CREATE INDEX support_timeline_order ON support.timeline(tenant_id,warehouse_id,incident_id,recorded_at,id);

CREATE TABLE support.investigation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    incident_id bigint NOT NULL,
    revision bigint NOT NULL CHECK (revision>0),
    purpose varchar(14) NOT NULL CHECK (purpose IN ('INVESTIGATE','VERIFY')),
    status varchar(16) NOT NULL DEFAULT 'READY' CHECK (status IN ('READY','RUNNING','COMPLETE','PARTIAL','CANCELLED')),
    active_step smallint NOT NULL DEFAULT 1 CHECK (active_step BETWEEN 1 AND 9),
    claim uuid,
    lease_expires_at timestamptz,
    budget_ms int NOT NULL CHECK (budget_ms BETWEEN 1000 AND 75000),
    baseline_id bigint,
    requested_by bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    finished_at timestamptz,
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,incident_id,id),
    UNIQUE (tenant_id,warehouse_id,incident_id,revision),
    FOREIGN KEY (tenant_id,warehouse_id,incident_id) REFERENCES support.incident(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,incident_id,baseline_id)
        REFERENCES support.investigation(tenant_id,warehouse_id,incident_id,id),
    CHECK ((claim IS NULL)=(lease_expires_at IS NULL)),
    CHECK ((claim IS NOT NULL)=(status='RUNNING')),
    CHECK ((baseline_id IS NOT NULL)=(purpose='VERIFY')),
    CHECK ((finished_at IS NOT NULL)=(status IN ('COMPLETE','PARTIAL','CANCELLED')))
);
CREATE UNIQUE INDEX support_active_investigation ON support.investigation(tenant_id,warehouse_id,incident_id)
    WHERE status IN ('READY','RUNNING');

CREATE TABLE support.investigation_step (
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    investigation_id bigint NOT NULL,
    sequence smallint NOT NULL CHECK (sequence BETWEEN 1 AND 8),
    kind varchar(20) NOT NULL CHECK (kind IN ('TEMPLATE','REGISTERED_READ','KNOWLEDGE','ASSESS','REPORT')),
    code varchar(64) NOT NULL,
    permission varchar(80) REFERENCES iam.permission_master(code),
    status varchar(16) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','SUCCEEDED','NO_MATCH','DENIED','FAILED')),
    duration_ms int CHECK (duration_ms>=0),
    outcome_code varchar(64),
    completed_at timestamptz,
    PRIMARY KEY (tenant_id,warehouse_id,investigation_id,sequence),
    FOREIGN KEY (tenant_id,warehouse_id,investigation_id) REFERENCES support.investigation(tenant_id,warehouse_id,id),
    CHECK ((status='PENDING')=(completed_at IS NULL))
);

ALTER TABLE workbench.query_history ADD CONSTRAINT workbench_query_history_scope_identity UNIQUE (tenant_id,warehouse_id,id);

CREATE TABLE support.evidence (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    investigation_id bigint NOT NULL,
    step smallint NOT NULL,
    source varchar(64) NOT NULL,
    source_reference varchar(100),
    source_permission varchar(80) REFERENCES iam.permission_master(code),
    observation varchar(16) NOT NULL CHECK (observation IN ('OBSERVED','NO_MATCH','UNAVAILABLE')),
    occurred_at timestamptz,
    time_kind varchar(16) NOT NULL CHECK (time_kind IN ('CREATED','EXECUTED','ACKNOWLEDGED','OBSERVED')),
    observed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    correlation_id uuid NOT NULL,
    source_correlation_id uuid,
    validation_id uuid,
    query_history_id bigint,
    document_id bigint,
    facts jsonb NOT NULL CHECK (jsonb_typeof(facts)='object' AND pg_column_size(facts)<=8192),
    UNIQUE (tenant_id,warehouse_id,investigation_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,investigation_id,step)
        REFERENCES support.investigation_step(tenant_id,warehouse_id,investigation_id,sequence),
    FOREIGN KEY (tenant_id,warehouse_id,validation_id)
        REFERENCES workbench.validation(tenant_id,warehouse_id,id) ON DELETE SET NULL (validation_id),
    FOREIGN KEY (tenant_id,warehouse_id,query_history_id)
        REFERENCES workbench.query_history(tenant_id,warehouse_id,id) ON DELETE SET NULL (query_history_id),
    FOREIGN KEY (tenant_id,warehouse_id,document_id)
        REFERENCES knowledge.document(tenant_id,warehouse_id,id)
);
CREATE INDEX support_evidence_order ON support.evidence(tenant_id,warehouse_id,investigation_id,occurred_at,id);

CREATE TABLE support.assessment (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    investigation_id bigint NOT NULL,
    conclusion varchar(10) NOT NULL CHECK (conclusion IN ('CONFIRMED','PROBABLE','POSSIBLE','UNKNOWN','REJECTED')),
    finding_code varchar(64) NOT NULL,
    basis varchar(16) NOT NULL CHECK (basis IN ('DETERMINISTIC','MODEL','ENGINEER')),
    provider varchar(80),
    prompt_version varchar(64),
    model_latency_ms int CHECK (model_latency_ms>=0),
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,investigation_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,investigation_id) REFERENCES support.investigation(tenant_id,warehouse_id,id),
    CHECK (conclusion<>'CONFIRMED' OR basis='DETERMINISTIC')
);
CREATE TABLE support.assessment_evidence (
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    investigation_id bigint NOT NULL,
    assessment_id bigint NOT NULL,
    evidence_id bigint NOT NULL,
    relationship varchar(12) NOT NULL CHECK (relationship IN ('SUPPORTS','CONTRADICTS','CONTEXT')),
    PRIMARY KEY (tenant_id,warehouse_id,investigation_id,assessment_id,evidence_id),
    FOREIGN KEY (tenant_id,warehouse_id,investigation_id,assessment_id)
        REFERENCES support.assessment(tenant_id,warehouse_id,investigation_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,investigation_id,evidence_id)
        REFERENCES support.evidence(tenant_id,warehouse_id,investigation_id,id)
);

CREATE TABLE support.investigation_report (
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    investigation_id bigint NOT NULL,
    impact jsonb NOT NULL CHECK (jsonb_typeof(impact)='object'),
    resolution jsonb NOT NULL CHECK (jsonb_typeof(resolution)='object'),
    verification varchar(24) CHECK (verification IN ('RESOLVED','UNRESOLVED','INSUFFICIENT_EVIDENCE')),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id,warehouse_id,investigation_id),
    FOREIGN KEY (tenant_id,warehouse_id,investigation_id) REFERENCES support.investigation(tenant_id,warehouse_id,id)
);

CREATE TABLE support.article (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    code varchar(48) NOT NULL CHECK (code ~ '^[A-Z][A-Z0-9_-]{0,47}$'),
    kind varchar(12) NOT NULL CHECK (kind IN ('KNOWN_ERROR','RUNBOOK')),
    category varchar(24) NOT NULL REFERENCES support.category(code),
    revision int NOT NULL CHECK (revision>0),
    status varchar(12) NOT NULL CHECK (status IN ('PUBLISHED','RETIRED')),
    document jsonb NOT NULL CHECK (jsonb_typeof(document)='object' AND pg_column_size(document)<=16384),
    published_by bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    published_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,code,revision),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES workbench.warehouse_scope(tenant_id,warehouse_id)
);

INSERT INTO iam.permission_master(code,name,global_only) VALUES
    ('support.read','Read warehouse support incidents',false),
    ('support.create','Report warehouse incidents',false),
    ('support.assign','Assign and triage warehouse incidents',false),
    ('support.investigate','Plan and run warehouse investigations',false),
    ('support.evidence','Inspect permitted investigation evidence',false),
    ('support.review','Review resolution plans and record manual actions',false),
    ('support.verify','Run read-only verification',false),
    ('support.close','Close or reopen warehouse incidents',false),
    ('support.known_error.publish','Publish scoped known errors',false),
    ('support.runbook.publish','Publish scoped support runbooks',false);

INSERT INTO iam.role_permission(role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE p.code LIKE 'support.%' AND r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN','WAREHOUSE_MANAGER')
ON CONFLICT DO NOTHING;

GRANT SELECT ON ALL TABLES IN SCHEMA support TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA support TO warehouse_runtime;
GRANT INSERT ON support.incident,support.timeline,support.investigation,support.investigation_step,support.evidence,
    support.assessment,support.assessment_evidence,support.investigation_report,support.article TO warehouse_runtime;
GRANT UPDATE (severity,status,assignee_id,version,updated_at) ON support.incident TO warehouse_runtime;
GRANT UPDATE (status,active_step,claim,lease_expires_at,finished_at) ON support.investigation TO warehouse_runtime;
GRANT UPDATE (status,duration_ms,outcome_code,completed_at) ON support.investigation_step TO warehouse_runtime;
