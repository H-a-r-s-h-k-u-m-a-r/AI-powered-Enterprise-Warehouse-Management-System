CREATE SCHEMA ai;
CREATE SCHEMA knowledge;

CREATE TABLE ai.prompt_version (
    code varchar(64) PRIMARY KEY,
    purpose varchar(200) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
INSERT INTO ai.prompt_version VALUES ('warehouse-intent-v1','Classify static, sanitized intent vocabulary within the approved registry');

CREATE TABLE ai.model_configuration (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    revision bigint NOT NULL CHECK (revision>0),
    provider varchar(16) NOT NULL CHECK (provider IN ('LOCAL','GEMINI')),
    allow_external_classification boolean NOT NULL,
    prompt_code varchar(64) NOT NULL DEFAULT 'warehouse-intent-v1' REFERENCES ai.prompt_version(code),
    author_id bigint NOT NULL REFERENCES iam.user_profile(id), correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((provider='GEMINI')=allow_external_classification),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,revision),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE ai.conversation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    owner_id bigint NOT NULL REFERENCES iam.user_profile(id),
    title varchar(100) NOT NULL CHECK (btrim(title)<>''),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    expires_at timestamptz NOT NULL DEFAULT (clock_timestamp()+interval '30 days'),
    deleted_at timestamptz,
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,owner_id,id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);
CREATE INDEX ai_conversation_owner_idx ON ai.conversation(tenant_id,warehouse_id,owner_id,updated_at DESC,id DESC)
    WHERE deleted_at IS NULL;

CREATE TABLE ai.request_context (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    conversation_id bigint NOT NULL, actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    client_key uuid NOT NULL, correlation_id uuid NOT NULL UNIQUE, fingerprint char(64) NOT NULL,
    context_route varchar(80), context_reference bigint CHECK (context_reference>0),
    warehouse_date date NOT NULL, warehouse_zone varchar(80) NOT NULL,
    configuration_id bigint, prompt_code varchar(64) NOT NULL REFERENCES ai.prompt_version(code),
    status varchar(12) NOT NULL CHECK (status IN ('RUNNING','COMPLETED','FAILED')),
    error_code varchar(48), latency_ms bigint CHECK (latency_ms>=0),
    started_at timestamptz NOT NULL DEFAULT clock_timestamp(), finished_at timestamptz,
    CHECK ((status='RUNNING')=(finished_at IS NULL)),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,conversation_id,client_key),
    UNIQUE (tenant_id,warehouse_id,conversation_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,actor_id,conversation_id) REFERENCES ai.conversation(tenant_id,warehouse_id,owner_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,configuration_id) REFERENCES ai.model_configuration(tenant_id,warehouse_id,id)
);
CREATE INDEX ai_rate_limit_idx ON ai.request_context(tenant_id,warehouse_id,actor_id,started_at DESC);
CREATE UNIQUE INDEX ai_one_active_turn_idx ON ai.request_context(conversation_id) WHERE status='RUNNING';

CREATE TABLE ai.message (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    conversation_id bigint NOT NULL, request_id bigint NOT NULL,
    role varchar(12) NOT NULL CHECK (role IN ('USER','ASSISTANT')),
    content varchar(2200) NOT NULL,
    structured jsonb CHECK (structured IS NULL OR jsonb_typeof(structured)='object'),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,request_id,role),
    FOREIGN KEY (tenant_id,warehouse_id,conversation_id,request_id)
        REFERENCES ai.request_context(tenant_id,warehouse_id,conversation_id,id)
);
CREATE INDEX ai_message_history_idx ON ai.message(tenant_id,warehouse_id,conversation_id,id DESC);

CREATE TABLE ai.tool_definition (
    code varchar(48) PRIMARY KEY, description varchar(120) NOT NULL,
    permission_code varchar(80) NOT NULL REFERENCES iam.permission_master(code),
    risk varchar(20) NOT NULL CHECK (risk='READ_ONLY'), timeout_ms int NOT NULL CHECK (timeout_ms BETWEEN 100 AND 5000),
    policy varchar(24) NOT NULL CHECK (policy='SIGNED_USER_READ'), audit_required boolean NOT NULL CHECK (audit_required)
);

CREATE TABLE ai.tool_execution (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, request_id bigint NOT NULL,
    tool_code varchar(48) NOT NULL CHECK (btrim(tool_code)<>''),
    status varchar(12) NOT NULL CHECK (status IN ('SUCCEEDED','DENIED','INVALID','FAILED','TIMEOUT')),
    row_count int CHECK (row_count BETWEEN 0 AND 8), latency_ms bigint NOT NULL CHECK (latency_ms>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,request_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,request_id) REFERENCES ai.request_context(tenant_id,warehouse_id,id)
);

CREATE TABLE ai.action_proposal (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, request_id bigint NOT NULL,
    operation varchar(40) NOT NULL CHECK (operation IN ('RELEASE_WAVE','RETRY_JOB','REPLAY_MESSAGE','ADJUST_INVENTORY','CANCEL_SHIPMENT')),
    target_id bigint NOT NULL CHECK (target_id>0), required_permission varchar(80) NOT NULL REFERENCES iam.permission_master(code),
    effect varchar(280) NOT NULL, status varchar(16) NOT NULL DEFAULT 'PROPOSED' CHECK (status='PROPOSED'),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,request_id,operation,target_id),
    FOREIGN KEY (tenant_id,warehouse_id,request_id) REFERENCES ai.request_context(tenant_id,warehouse_id,id)
);

CREATE TABLE ai.feedback (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, request_id bigint NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    rating varchar(16) NOT NULL CHECK (rating IN ('HELPFUL','UNHELPFUL')),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,request_id,actor_id),
    FOREIGN KEY (tenant_id,warehouse_id,request_id) REFERENCES ai.request_context(tenant_id,warehouse_id,id)
);

CREATE TABLE ai.usage_record (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, request_id bigint NOT NULL,
    provider varchar(16) NOT NULL CHECK (provider IN ('LOCAL','GEMINI','UNAVAILABLE')),
    model varchar(80), input_tokens int CHECK (input_tokens>=0), output_tokens int CHECK (output_tokens>=0),
    UNIQUE (tenant_id,warehouse_id,request_id),
    FOREIGN KEY (tenant_id,warehouse_id,request_id) REFERENCES ai.request_context(tenant_id,warehouse_id,id)
);

CREATE TABLE ai.evaluation_result (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    suite varchar(48) NOT NULL, case_code varchar(64) NOT NULL,
    prompt_code varchar(64) NOT NULL REFERENCES ai.prompt_version(code),
    provider varchar(16) NOT NULL CHECK (provider IN ('LOCAL','GEMINI')), passed boolean NOT NULL,
    failure_code varchar(48), observed_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE knowledge.document (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    code varchar(50) NOT NULL CHECK (code ~ '^[A-Z0-9_-]+$'), title varchar(160) NOT NULL,
    visibility varchar(14) NOT NULL CHECK (visibility IN ('WAREHOUSE','ADMINISTRATORS')),
    active boolean NOT NULL DEFAULT true, version bigint NOT NULL DEFAULT 0,
    created_by bigint NOT NULL REFERENCES iam.user_profile(id), created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,code),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE knowledge.document_version (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, document_id bigint NOT NULL,
    revision bigint NOT NULL CHECK (revision>0), digest char(64) NOT NULL,
    source_reference varchar(180) NOT NULL, correlation_id uuid NOT NULL,
    author_id bigint NOT NULL REFERENCES iam.user_profile(id), created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,document_id,revision),
    FOREIGN KEY (tenant_id,warehouse_id,document_id) REFERENCES knowledge.document(tenant_id,warehouse_id,id)
);

CREATE TABLE knowledge.chunk (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, version_id bigint NOT NULL,
    ordinal int NOT NULL CHECK (ordinal>0),
    content varchar(1000) NOT NULL CHECK (btrim(content)<>''),
    search_terms tsvector GENERATED ALWAYS AS (to_tsvector('english'::regconfig,content)) STORED,
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,version_id,ordinal),
    FOREIGN KEY (tenant_id,warehouse_id,version_id) REFERENCES knowledge.document_version(tenant_id,warehouse_id,id)
);
CREATE INDEX knowledge_lexical_idx ON knowledge.chunk USING GIN(search_terms);
CREATE INDEX knowledge_chunk_scope_idx ON knowledge.chunk(tenant_id,warehouse_id,version_id);

CREATE TABLE knowledge.embedding_metadata (
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, chunk_id bigint NOT NULL,
    provider varchar(32) NOT NULL, model varchar(80) NOT NULL, dimensions int NOT NULL CHECK (dimensions>0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id,warehouse_id,chunk_id,provider,model),
    FOREIGN KEY (tenant_id,warehouse_id,chunk_id) REFERENCES knowledge.chunk(tenant_id,warehouse_id,id)
);

CREATE TABLE knowledge.retrieval_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, request_id bigint NOT NULL,
    chunk_id bigint NOT NULL, position int NOT NULL CHECK (position BETWEEN 1 AND 5),
    UNIQUE (tenant_id,warehouse_id,request_id,chunk_id),
    FOREIGN KEY (tenant_id,warehouse_id,request_id) REFERENCES ai.request_context(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,chunk_id) REFERENCES knowledge.chunk(tenant_id,warehouse_id,id)
);

CREATE TABLE ai.response_evidence (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, request_id bigint NOT NULL,
    execution_id bigint NOT NULL, ordinal int NOT NULL CHECK (ordinal BETWEEN 1 AND 8),
    source_kind varchar(20) NOT NULL CHECK (source_kind IN ('BUSINESS','DIAGNOSTIC','KNOWLEDGE')),
    reference_id bigint CHECK (reference_id>0), evidence jsonb CHECK (evidence IS NULL OR jsonb_typeof(evidence)='object'),
    UNIQUE (tenant_id,warehouse_id,request_id,execution_id,ordinal),
    FOREIGN KEY (tenant_id,warehouse_id,request_id,execution_id) REFERENCES ai.tool_execution(tenant_id,warehouse_id,request_id,id)
);

GRANT USAGE ON SCHEMA ai,knowledge TO warehouse_runtime;
GRANT SELECT ON ALL TABLES IN SCHEMA ai,knowledge TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA ai,knowledge TO warehouse_runtime;
GRANT INSERT ON ai.model_configuration,ai.conversation,ai.request_context,ai.message,ai.tool_execution,ai.response_evidence,
    ai.action_proposal,ai.usage_record,ai.feedback TO warehouse_runtime;
GRANT UPDATE (title,version,updated_at,deleted_at) ON ai.conversation TO warehouse_runtime;
GRANT UPDATE (status,error_code,latency_ms,finished_at) ON ai.request_context TO warehouse_runtime;
GRANT UPDATE (content,structured) ON ai.message TO warehouse_runtime;
GRANT UPDATE (evidence) ON ai.response_evidence TO warehouse_runtime;
GRANT INSERT ON knowledge.document,knowledge.document_version,knowledge.chunk,knowledge.retrieval_history TO warehouse_runtime;
GRANT UPDATE (active,version) ON knowledge.document TO warehouse_runtime;

INSERT INTO iam.permission_master(code,name,global_only) VALUES
    ('ai.conversation.manage','Manage own scoped conversations',false),
    ('ai.knowledge.read','Retrieve approved warehouse knowledge',false),
    ('ai.knowledge.manage','Register and publish warehouse knowledge',false),
    ('ai.tools.read','Retrieve authorized operational evidence',false),
    ('ai.propose','Record scoped action proposals for review',false),
    ('ai.configure','Configure warehouse model policy',false),
    ('ai.audit.read','Review scoped Copilot audit metadata',false);
INSERT INTO iam.role_permission(role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE p.code IN ('ai.copilot.use','ai.conversation.manage','ai.knowledge.read','ai.knowledge.manage',
                  'ai.tools.read','ai.propose','ai.configure','ai.audit.read')
    AND (r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN','WAREHOUSE_MANAGER')
       OR r.code='WAREHOUSE_VIEWER' AND p.code IN ('ai.copilot.use','ai.conversation.manage','ai.knowledge.read','ai.tools.read'))
ON CONFLICT DO NOTHING;
