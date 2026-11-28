CREATE SCHEMA scheduler;
CREATE SCHEMA monitoring;

CREATE TABLE scheduler.job_group (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    code varchar(64) NOT NULL CHECK (code ~ '^[A-Z0-9_-]+$'),
    name varchar(120) NOT NULL CHECK (btrim(name)<>''),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,code),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE scheduler.execution_host (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    code varchar(64) NOT NULL CHECK (code ~ '^[A-Z0-9_-]+$'),
    environment varchar(40) NOT NULL CHECK (btrim(environment)<>''),
    application varchar(64) NOT NULL CHECK (btrim(application)<>''),
    capabilities text[] NOT NULL CHECK (cardinality(capabilities)>0),
    enabled boolean NOT NULL DEFAULT true,
    heartbeat_at timestamptz,
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,code),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE scheduler.job_definition (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    code varchar(64) NOT NULL CHECK (code ~ '^[A-Z0-9_-]+$'),
    handler varchar(40) NOT NULL CHECK (handler IN ('HEALTH_CHECK','OUTBOX_DELIVERY','INBOUND_PROCESS',
        'MESSAGE_RETRY','RECONCILIATION','ELIGIBILITY_REFRESH','RESERVATION_EXPIRY','OPERATIONAL_RETENTION')),
    group_id bigint, host_id bigint,
    parameters jsonb NOT NULL DEFAULT '{}' CHECK (jsonb_typeof(parameters)='object'),
    enabled boolean NOT NULL DEFAULT true, held boolean NOT NULL DEFAULT false,
    priority int NOT NULL DEFAULT 100 CHECK (priority BETWEEN 1 AND 999),
    timeout_seconds int NOT NULL CHECK (timeout_seconds BETWEEN 1 AND 900),
    grace_seconds int NOT NULL CHECK (grace_seconds BETWEEN 1 AND 86400),
    max_attempts int NOT NULL DEFAULT 1 CHECK (max_attempts BETWEEN 1 AND 10),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,code),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id),
    FOREIGN KEY (tenant_id,warehouse_id,group_id) REFERENCES scheduler.job_group(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,host_id) REFERENCES scheduler.execution_host(tenant_id,warehouse_id,id)
);

CREATE TABLE scheduler.job_schedule (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, job_id bigint NOT NULL,
    kind varchar(10) NOT NULL CHECK (kind IN ('CRON','INTERVAL','ONCE')),
    cron_expression varchar(120), interval_seconds int CHECK (interval_seconds BETWEEN 1 AND 31536000),
    first_at timestamptz NOT NULL, next_at timestamptz, time_zone varchar(80) NOT NULL,
    misfire varchar(12) NOT NULL CHECK (misfire IN ('SKIP','FIRE_ONCE')),
    enabled boolean NOT NULL DEFAULT true,
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((kind='CRON')=(cron_expression IS NOT NULL) AND (kind='INTERVAL')=(interval_seconds IS NOT NULL)),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,job_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,job_id) REFERENCES scheduler.job_definition(tenant_id,warehouse_id,id)
);
CREATE INDEX console_schedule_due_idx ON scheduler.job_schedule(next_at,id) WHERE enabled AND next_at IS NOT NULL;

CREATE TABLE scheduler.job_dependency (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    job_id bigint NOT NULL, prerequisite_id bigint NOT NULL,
    active boolean NOT NULL DEFAULT true, version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (job_id<>prerequisite_id),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,job_id,prerequisite_id),
    FOREIGN KEY (tenant_id,warehouse_id,job_id) REFERENCES scheduler.job_definition(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,prerequisite_id) REFERENCES scheduler.job_definition(tenant_id,warehouse_id,id)
);
CREATE INDEX console_dependency_prerequisite_idx ON scheduler.job_dependency(tenant_id,warehouse_id,prerequisite_id) WHERE active;

CREATE TABLE scheduler.maintenance_window (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, group_id bigint,
    starts_at timestamptz NOT NULL, ends_at timestamptz NOT NULL CHECK (ends_at>starts_at),
    reason varchar(280) NOT NULL CHECK (btrim(reason)<>''),
    active boolean NOT NULL DEFAULT true, version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id),
    FOREIGN KEY (tenant_id,warehouse_id,group_id) REFERENCES scheduler.job_group(tenant_id,warehouse_id,id)
);
CREATE INDEX console_maintenance_scope_idx ON scheduler.maintenance_window(tenant_id,warehouse_id,ends_at) WHERE active;

CREATE TABLE scheduler.job_execution (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, job_id bigint NOT NULL,
    schedule_id bigint, requested_by bigint REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, scheduled_at timestamptz NOT NULL, available_at timestamptz NOT NULL,
    grace_at timestamptz NOT NULL CHECK (grace_at>=scheduled_at),
    status varchar(20) NOT NULL CHECK (status IN ('QUEUED','RUNNING','CANCEL_REQUESTED','SUCCEEDED','FAILED',
        'TIMED_OUT','STALE','CANCELLED','MISFIRED')),
    handler varchar(40) NOT NULL, parameters jsonb NOT NULL CHECK (jsonb_typeof(parameters)='object'),
    priority int NOT NULL CHECK (priority BETWEEN 1 AND 999),
    timeout_seconds int NOT NULL CHECK (timeout_seconds BETWEEN 1 AND 900),
    max_attempts int NOT NULL CHECK (max_attempts BETWEEN 1 AND 10),
    host_id bigint, claim_token uuid, lease_until timestamptz, deadline_at timestamptz,
    started_at timestamptz, completed_at timestamptz,
    result_code varchar(64), result_count bigint CHECK (result_count>=0),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,schedule_id,scheduled_at),
    CHECK ((status IN ('RUNNING','CANCEL_REQUESTED'))=(claim_token IS NOT NULL AND lease_until IS NOT NULL AND deadline_at IS NOT NULL)),
    CHECK ((status NOT IN ('RUNNING','CANCEL_REQUESTED','QUEUED'))=(completed_at IS NOT NULL)),
    FOREIGN KEY (tenant_id,warehouse_id,job_id) REFERENCES scheduler.job_definition(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,job_id,schedule_id) REFERENCES scheduler.job_schedule(tenant_id,warehouse_id,job_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,host_id) REFERENCES scheduler.execution_host(tenant_id,warehouse_id,id)
);
CREATE UNIQUE INDEX console_one_active_execution_idx ON scheduler.job_execution(tenant_id,warehouse_id,job_id)
    WHERE status IN ('RUNNING','CANCEL_REQUESTED');
CREATE INDEX console_execution_queue_idx ON scheduler.job_execution(priority,available_at,id) WHERE status='QUEUED';
CREATE INDEX console_execution_scope_idx ON scheduler.job_execution(tenant_id,warehouse_id,job_id,id DESC);
CREATE INDEX console_execution_lease_idx ON scheduler.job_execution(lease_until) WHERE status IN ('RUNNING','CANCEL_REQUESTED');

CREATE TABLE scheduler.job_attempt (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, execution_id bigint NOT NULL, host_id bigint NOT NULL,
    attempt_number int NOT NULL CHECK (attempt_number>0),
    started_at timestamptz NOT NULL, finished_at timestamptz,
    status varchar(16) NOT NULL CHECK (status IN ('RUNNING','SUCCEEDED','FAILED','TIMED_OUT','STALE','CANCELLED')),
    result_code varchar(64),
    CHECK ((status='RUNNING')=(finished_at IS NULL)),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,execution_id,attempt_number),
    FOREIGN KEY (tenant_id,warehouse_id,execution_id) REFERENCES scheduler.job_execution(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,host_id) REFERENCES scheduler.execution_host(tenant_id,warehouse_id,id)
);

CREATE TABLE monitoring.health_check (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    check_code varchar(40) NOT NULL CHECK (check_code ~ '^[A-Z0-9_]+$'),
    threshold_value bigint CHECK (threshold_value>=0),
    enabled boolean NOT NULL DEFAULT true, version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,check_code),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE monitoring.health_result (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    execution_id bigint, check_id bigint, check_code varchar(40) NOT NULL,
    status varchar(10) NOT NULL CHECK (status IN ('PASS','FAIL','UNKNOWN')),
    measured_value numeric(24,6), unit varchar(20),
    observed_at timestamptz NOT NULL DEFAULT clock_timestamp(), correlation_id uuid NOT NULL,
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id),
    FOREIGN KEY (tenant_id,warehouse_id,execution_id) REFERENCES scheduler.job_execution(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,check_id) REFERENCES monitoring.health_check(tenant_id,warehouse_id,id)
);
CREATE INDEX console_health_results_idx ON monitoring.health_result(tenant_id,warehouse_id,check_code,id DESC);

CREATE TABLE monitoring.alert (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    code varchar(64) NOT NULL CHECK (code ~ '^[A-Z0-9_]+$'),
    reference_type varchar(32) NOT NULL, reference_id bigint NOT NULL CHECK (reference_id>0),
    severity varchar(8) NOT NULL CHECK (severity IN ('INFO','WARNING','ERROR','CRITICAL')),
    status varchar(14) NOT NULL CHECK (status IN ('OPEN','ACKNOWLEDGED','RESOLVED')),
    owner_id bigint REFERENCES iam.user_profile(id),
    occurrence_count int NOT NULL DEFAULT 1 CHECK (occurrence_count>0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(), last_seen_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    correlation_id uuid NOT NULL,
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);
CREATE UNIQUE INDEX console_active_alert_idx ON monitoring.alert(tenant_id,warehouse_id,code,reference_type,reference_id) WHERE status<>'RESOLVED';
CREATE INDEX console_alert_scope_idx ON monitoring.alert(tenant_id,warehouse_id,status,id DESC);

CREATE TABLE monitoring.alert_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, alert_id bigint NOT NULL,
    action varchar(16) NOT NULL CHECK (action IN ('DETECTED','ACKNOWLEDGED','RESOLVED')),
    actor_id bigint REFERENCES iam.user_profile(id), reason varchar(280),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id,alert_id) REFERENCES monitoring.alert(tenant_id,warehouse_id,id)
);

CREATE TABLE monitoring.operational_log (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    execution_id bigint, message_id bigint,
    service varchar(32) NOT NULL,
    severity varchar(8) NOT NULL CHECK (severity IN ('INFO','WARNING','ERROR')),
    code varchar(64) NOT NULL CHECK (code ~ '^[A-Z0-9_]+$'), measured_count bigint CHECK (measured_count>=0),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id),
    FOREIGN KEY (tenant_id,warehouse_id,execution_id) REFERENCES scheduler.job_execution(tenant_id,warehouse_id,id)
);
CREATE INDEX console_logs_scope_time_idx ON monitoring.operational_log(tenant_id,warehouse_id,created_at DESC,id DESC);
CREATE INDEX console_logs_correlation_idx ON monitoring.operational_log(tenant_id,warehouse_id,correlation_id);

GRANT USAGE ON SCHEMA scheduler,monitoring TO warehouse_runtime;
GRANT SELECT,INSERT ON ALL TABLES IN SCHEMA scheduler,monitoring TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA scheduler,monitoring TO warehouse_runtime;
GRANT UPDATE (name,version) ON scheduler.job_group TO warehouse_runtime;
GRANT UPDATE (environment,application,capabilities,enabled,heartbeat_at,version) ON scheduler.execution_host TO warehouse_runtime;
GRANT UPDATE (group_id,host_id,parameters,enabled,held,priority,timeout_seconds,grace_seconds,max_attempts,version)
    ON scheduler.job_definition TO warehouse_runtime;
GRANT UPDATE (kind,cron_expression,interval_seconds,first_at,next_at,time_zone,misfire,enabled,version)
    ON scheduler.job_schedule TO warehouse_runtime;
GRANT UPDATE (active,version) ON scheduler.job_dependency,scheduler.maintenance_window TO warehouse_runtime;
GRANT UPDATE (available_at,status,host_id,claim_token,lease_until,deadline_at,started_at,completed_at,result_code,result_count,version)
    ON scheduler.job_execution TO warehouse_runtime;
GRANT UPDATE (finished_at,status,result_code) ON scheduler.job_attempt TO warehouse_runtime;
GRANT UPDATE (threshold_value,enabled,version) ON monitoring.health_check TO warehouse_runtime;
GRANT UPDATE (status,owner_id,occurrence_count,last_seen_at,version) ON monitoring.alert TO warehouse_runtime;

INSERT INTO iam.permission_master (code,name,global_only) VALUES
    ('console.read','Read scoped console records',false),
    ('console.job.manage','Configure warehouse jobs and dependencies',false),
    ('console.job.run','Queue ad-hoc warehouse jobs',false),
    ('console.job.hold','Hold and resume warehouse jobs',false),
    ('console.job.recover','Retry and cancel warehouse executions',false),
    ('console.host.manage','Register warehouse execution hosts',false),
    ('console.health.read','Inspect warehouse health',false),
    ('console.alert.manage','Acknowledge and resolve operational alerts',false);
INSERT INTO iam.role_permission(role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE p.code LIKE 'console.%' AND (r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN','WAREHOUSE_MANAGER')
    OR (r.code='WAREHOUSE_VIEWER' AND p.code IN ('console.read','console.health.read')));
