CREATE SCHEMA integration;

CREATE TABLE integration.external_system (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    code varchar(64) NOT NULL CHECK (code ~ '^[A-Z0-9_-]+$'),
    name varchar(120) NOT NULL CHECK (btrim(name)<>''),
    identity_id bigint REFERENCES iam.service_account(id),
    enabled boolean NOT NULL DEFAULT true, version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,code),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE integration.endpoint (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, system_id bigint NOT NULL,
    code varchar(64) NOT NULL CHECK (code ~ '^[A-Z0-9_-]+$'),
    transport varchar(12) NOT NULL CHECK (transport IN ('HTTP','SFTP')),
    destination_ref varchar(64) NOT NULL CHECK (destination_ref ~ '^[A-Z][A-Z0-9_]*$'),
    secret_ref varchar(64) CHECK (secret_ref ~ '^[A-Z][A-Z0-9_]*$'),
    enabled boolean NOT NULL DEFAULT true, version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,system_id,code), UNIQUE (tenant_id,warehouse_id,system_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,system_id) REFERENCES integration.external_system(tenant_id,warehouse_id,id)
);

CREATE TABLE integration.transformation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    code varchar(64) NOT NULL CHECK (code ~ '^[A-Z0-9_-]+$'),
    revision int NOT NULL CHECK (revision>0),
    aliases jsonb NOT NULL DEFAULT '{}' CHECK (jsonb_typeof(aliases)='object'),
    created_by bigint NOT NULL REFERENCES iam.user_profile(id), correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,code,revision),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE integration.interface_definition (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, system_id bigint NOT NULL,
    code varchar(64) NOT NULL CHECK (code ~ '^[A-Z0-9_-]+$'), revision int NOT NULL CHECK (revision>0),
    direction varchar(8) NOT NULL CHECK (direction IN ('INBOUND','OUTBOUND')),
    transaction_type varchar(32) NOT NULL CHECK (transaction_type IN ('ITEM','PURCHASE_ORDER','ASN','OUTBOUND_ORDER',
        'ORDER_CANCELLATION','INVENTORY_SNAPSHOT','BUSINESS_EVENT')),
    transport varchar(12) NOT NULL CHECK (transport IN ('REST_JSON','CSV','WEBHOOK','HTTP','SFTP','SOAP','EDI')),
    schema_version int NOT NULL CHECK (schema_version>0),
    mapping_id bigint, endpoint_id bigint,
    acknowledgement varchar(15) NOT NULL CHECK (acknowledgement IN ('HTTP_OK','EVENT_ID')),
    timeout_seconds int NOT NULL CHECK (timeout_seconds BETWEEN 1 AND 60),
    max_attempts int NOT NULL CHECK (max_attempts BETWEEN 1 AND 10),
    initial_retry_seconds int NOT NULL CHECK (initial_retry_seconds BETWEEN 1 AND 3600),
    active boolean NOT NULL DEFAULT true, created_by bigint NOT NULL REFERENCES iam.user_profile(id), correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((direction='OUTBOUND')=(endpoint_id IS NOT NULL)),
    CHECK ((direction='OUTBOUND')=(transaction_type='BUSINESS_EVENT')),
    CHECK (direction='INBOUND' AND transport IN ('REST_JSON','CSV','WEBHOOK','SFTP','SOAP','EDI')
        OR direction='OUTBOUND' AND transport IN ('HTTP','SFTP','SOAP','EDI')),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,system_id,id),
    UNIQUE (tenant_id,warehouse_id,system_id,code,revision),
    FOREIGN KEY (tenant_id,warehouse_id,system_id) REFERENCES integration.external_system(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,mapping_id) REFERENCES integration.transformation(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,system_id,endpoint_id) REFERENCES integration.endpoint(tenant_id,warehouse_id,system_id,id)
);
CREATE UNIQUE INDEX integration_effective_interface_idx ON integration.interface_definition(tenant_id,warehouse_id,system_id,code)
    WHERE active;

CREATE TABLE integration.message (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, system_id bigint NOT NULL, interface_id bigint NOT NULL,
    external_id varchar(120) NOT NULL CHECK (external_id ~ '^[A-Za-z0-9._:-]+$'),
    fingerprint char(64) NOT NULL, content_type varchar(20) NOT NULL CHECK (content_type IN ('application/json','text/csv')),
    correlation_id uuid NOT NULL, received_by bigint NOT NULL REFERENCES iam.user_profile(id),
    status varchar(16) NOT NULL CHECK (status IN ('RECEIVED','PROCESSING','PROCESSED','RETRY_WAIT','FAILED','DEAD_LETTER')),
    available_at timestamptz NOT NULL DEFAULT clock_timestamp(), claim_token uuid, lease_until timestamptz,
    attempt_count int NOT NULL DEFAULT 0 CHECK (attempt_count>=0),
    handled_at timestamptz, error_code varchar(64),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((status='PROCESSING')=(claim_token IS NOT NULL AND lease_until IS NOT NULL)),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,system_id,external_id),
    FOREIGN KEY (tenant_id,warehouse_id,system_id,interface_id)
        REFERENCES integration.interface_definition(tenant_id,warehouse_id,system_id,id)
);
CREATE INDEX integration_inbound_queue_idx ON integration.message(tenant_id,warehouse_id,available_at,id)
    WHERE status IN ('RECEIVED','RETRY_WAIT');
CREATE INDEX integration_message_scope_idx ON integration.message(tenant_id,warehouse_id,status,id DESC);
CREATE INDEX integration_message_correlation_idx ON integration.message(tenant_id,warehouse_id,correlation_id);

CREATE TABLE integration.message_payload (
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, message_id bigint NOT NULL,
    original text NOT NULL CHECK (octet_length(original) BETWEEN 1 AND 524288),
    masked jsonb NOT NULL,
    PRIMARY KEY (tenant_id,warehouse_id,message_id),
    FOREIGN KEY (tenant_id,warehouse_id,message_id) REFERENCES integration.message(tenant_id,warehouse_id,id)
);

CREATE TABLE integration.message_attempt (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, message_id bigint NOT NULL,
    attempt_number int NOT NULL CHECK (attempt_number>0), started_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    finished_at timestamptz, status varchar(12) NOT NULL CHECK (status IN ('RUNNING','PROCESSED','FAILED','STALE')),
    error_code varchar(64), transformed_masked jsonb,
    business_kind varchar(40), business_id bigint CHECK (business_id>0), correlation_id uuid NOT NULL,
    CHECK ((status='RUNNING')=(finished_at IS NULL)),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,message_id,attempt_number),
    FOREIGN KEY (tenant_id,warehouse_id,message_id) REFERENCES integration.message(tenant_id,warehouse_id,id)
);

CREATE TABLE integration.message_detail (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, attempt_id bigint NOT NULL,
    row_number int CHECK (row_number>0), code varchar(64) NOT NULL, field_name varchar(80),
    business_id bigint CHECK (business_id>0), created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,attempt_id) REFERENCES integration.message_attempt(tenant_id,warehouse_id,id)
);

ALTER TABLE event.outbox_event ADD CONSTRAINT integration_outbox_scope_key UNIQUE (tenant_id,warehouse_id,id);
CREATE TABLE event.delivery_subscription (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, interface_id bigint NOT NULL,
    event_type varchar(80) NOT NULL CHECK (btrim(event_type)<>''),
    after_event_id bigint NOT NULL DEFAULT 0 CHECK (after_event_id>=0),
    active boolean NOT NULL DEFAULT true, version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,interface_id,event_type),
    FOREIGN KEY (tenant_id,warehouse_id,interface_id) REFERENCES integration.interface_definition(tenant_id,warehouse_id,id)
);

CREATE TABLE event.outbox_delivery (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, subscription_id bigint NOT NULL, event_id bigint NOT NULL,
    status varchar(16) NOT NULL CHECK (status IN ('QUEUED','DELIVERING','RETRY_WAIT','DELIVERED','ACKNOWLEDGED','DEAD_LETTER')),
    available_at timestamptz NOT NULL DEFAULT clock_timestamp(), claim_token uuid, lease_until timestamptz,
    attempt_count int NOT NULL DEFAULT 0 CHECK (attempt_count>=0),
    retry_count int NOT NULL DEFAULT 0 CHECK (retry_count>=0),
    last_error_code varchar(64), confirmed_at timestamptz,
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((status='DELIVERING')=(claim_token IS NOT NULL AND lease_until IS NOT NULL)),
    CHECK ((status IN ('DELIVERED','ACKNOWLEDGED'))=(confirmed_at IS NOT NULL)),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,subscription_id,event_id),
    FOREIGN KEY (tenant_id,warehouse_id,subscription_id) REFERENCES event.delivery_subscription(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,event_id) REFERENCES event.outbox_event(tenant_id,warehouse_id,id)
);
CREATE INDEX integration_delivery_queue_idx ON event.outbox_delivery(tenant_id,warehouse_id,available_at,id)
    WHERE status IN ('QUEUED','RETRY_WAIT');
CREATE INDEX integration_delivery_event_idx ON event.outbox_delivery(tenant_id,warehouse_id,event_id);

CREATE TABLE event.delivery_attempt (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, delivery_id bigint NOT NULL,
    attempt_number int NOT NULL CHECK (attempt_number>0),
    started_at timestamptz NOT NULL DEFAULT clock_timestamp(), finished_at timestamptz,
    status varchar(16) NOT NULL CHECK (status IN ('RUNNING','DELIVERED','ACKNOWLEDGED','FAILED','STALE')),
    http_status smallint CHECK (http_status BETWEEN 100 AND 599),
    response_size int CHECK (response_size>=0), error_code varchar(64), correlation_id uuid NOT NULL,
    CHECK ((status='RUNNING')=(finished_at IS NULL)),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,delivery_id,attempt_number),
    FOREIGN KEY (tenant_id,warehouse_id,delivery_id) REFERENCES event.outbox_delivery(tenant_id,warehouse_id,id)
);

CREATE TABLE event.delivery_acknowledgement (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, attempt_id bigint NOT NULL,
    external_event_id varchar(120) NOT NULL, acknowledged_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,attempt_id),
    FOREIGN KEY (tenant_id,warehouse_id,attempt_id) REFERENCES event.delivery_attempt(tenant_id,warehouse_id,id)
);

CREATE TABLE event.delivery_checkpoint (
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, subscription_id bigint NOT NULL,
    last_confirmed_event_id bigint NOT NULL,
    confirmed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id,warehouse_id,subscription_id),
    FOREIGN KEY (tenant_id,warehouse_id,subscription_id) REFERENCES event.delivery_subscription(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,last_confirmed_event_id) REFERENCES event.outbox_event(tenant_id,warehouse_id,id)
);

CREATE TABLE integration.replay_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, message_id bigint, delivery_id bigint,
    reason varchar(280) NOT NULL CHECK (btrim(reason)<>''),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id), correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((message_id IS NULL)<>(delivery_id IS NULL)),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,message_id) REFERENCES integration.message(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,delivery_id) REFERENCES event.outbox_delivery(tenant_id,warehouse_id,id)
);
ALTER TABLE monitoring.operational_log ADD FOREIGN KEY (tenant_id,warehouse_id,message_id)
    REFERENCES integration.message(tenant_id,warehouse_id,id);

GRANT USAGE ON SCHEMA integration TO warehouse_runtime;
GRANT SELECT,INSERT ON ALL TABLES IN SCHEMA integration TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA integration TO warehouse_runtime;
GRANT UPDATE (name,identity_id,enabled,version) ON integration.external_system TO warehouse_runtime;
GRANT UPDATE (enabled,version) ON integration.endpoint TO warehouse_runtime;
GRANT UPDATE (active) ON integration.interface_definition TO warehouse_runtime;
GRANT UPDATE (status,available_at,claim_token,lease_until,attempt_count,handled_at,error_code,version) ON integration.message TO warehouse_runtime;
GRANT UPDATE (finished_at,status,error_code,transformed_masked,business_kind,business_id) ON integration.message_attempt TO warehouse_runtime;
GRANT SELECT,INSERT ON event.delivery_subscription,event.outbox_delivery,event.delivery_attempt,
    event.delivery_acknowledgement,event.delivery_checkpoint TO warehouse_runtime;
GRANT USAGE ON SEQUENCE event.delivery_subscription_id_seq,event.outbox_delivery_id_seq,event.delivery_attempt_id_seq,
    event.delivery_acknowledgement_id_seq TO warehouse_runtime;
GRANT UPDATE (active,version) ON event.delivery_subscription TO warehouse_runtime;
GRANT UPDATE (status,available_at,claim_token,lease_until,attempt_count,retry_count,last_error_code,confirmed_at,version)
    ON event.outbox_delivery TO warehouse_runtime;
GRANT UPDATE (finished_at,status,http_status,response_size,error_code) ON event.delivery_attempt TO warehouse_runtime;
GRANT UPDATE (last_confirmed_event_id,confirmed_at) ON event.delivery_checkpoint TO warehouse_runtime;

INSERT INTO iam.permission_master (code,name,global_only) VALUES
    ('integration.read','Read scoped integration records',false),
    ('integration.configure','Configure approved systems, interfaces and subscriptions',false),
    ('integration.ingest','Submit external transactions as a bound service identity',false),
    ('integration.payload','Read masked external message payloads',false),
    ('integration.replay','Replay scoped integration records with audit evidence',false),
    ('integration.dead_letter','Recover dead-letter records',false),
    ('integration.diagnostics','Read integration diagnostic evidence',false);
INSERT INTO iam.role_permission(role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE p.code LIKE 'integration.%' AND p.code<>'integration.ingest'
    AND (r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN','WAREHOUSE_MANAGER')
        OR (r.code='WAREHOUSE_VIEWER' AND p.code='integration.read'));
