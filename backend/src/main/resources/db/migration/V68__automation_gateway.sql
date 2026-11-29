CREATE SCHEMA automation;
REVOKE ALL ON SCHEMA automation FROM PUBLIC;
GRANT USAGE ON SCHEMA automation TO warehouse_runtime;

CREATE TABLE automation.controller (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    code varchar(40) NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9_-]{0,39}$'),
    kind varchar(12) NOT NULL CHECK (kind IN ('PTL','CONVEYOR','SORTER','PRINTER','SCANNER','GENERIC')),
    service_account_id bigint REFERENCES iam.service_account(id),
    status varchar(12) NOT NULL CHECK (status IN ('ENABLED','DISABLED','MAINTENANCE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,code),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);

CREATE TABLE automation.adapter_configuration (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, controller_id bigint NOT NULL,
    revision bigint NOT NULL CHECK (revision>=0),
    protocol varchar(24) NOT NULL DEFAULT 'WAREHOUSEOS_HTTP_V1' CHECK (protocol='WAREHOUSEOS_HTTP_V1'),
    heartbeat_seconds integer NOT NULL CHECK (heartbeat_seconds BETWEEN 2 AND 300),
    acknowledgement_seconds integer NOT NULL CHECK (acknowledgement_seconds BETWEEN 2 AND 300),
    queue_seconds integer NOT NULL CHECK (queue_seconds BETWEEN 10 AND 3600),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,controller_id,revision),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id) REFERENCES automation.controller(tenant_id,warehouse_id,id)
);

CREATE TABLE automation.station (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, controller_id bigint NOT NULL,
    code varchar(40) NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9_-]{0,39}$'),
    zone_id bigint, location_id bigint,
    status varchar(12) NOT NULL CHECK (status IN ('ENABLED','DISABLED','MAINTENANCE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,controller_id,id), UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,code),
    CHECK (location_id IS NULL OR zone_id IS NOT NULL),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id) REFERENCES automation.controller(tenant_id,warehouse_id,id),
    FOREIGN KEY (warehouse_id,zone_id) REFERENCES facility.warehouse_zone(warehouse_id,id),
    FOREIGN KEY (warehouse_id,location_id) REFERENCES facility.location_master(warehouse_id,id)
);

CREATE TABLE automation.device_address (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    controller_id bigint NOT NULL, station_id bigint NOT NULL,
    address varchar(40) NOT NULL CHECK (address ~ '^[A-Z0-9][A-Z0-9_-]{0,39}$'),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,controller_id,address),
    UNIQUE (tenant_id,warehouse_id,controller_id,station_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id,station_id)
        REFERENCES automation.station(tenant_id,warehouse_id,controller_id,id)
);

CREATE TABLE automation.routing_rule (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    controller_id bigint NOT NULL, station_id bigint NOT NULL, address_id bigint NOT NULL,
    destination_code varchar(60) NOT NULL CHECK (btrim(destination_code)<>''),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,destination_code),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id,station_id,address_id)
        REFERENCES automation.device_address(tenant_id,warehouse_id,controller_id,station_id,id)
);

CREATE TABLE automation.connection_session (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, controller_id bigint NOT NULL,
    session_key uuid NOT NULL, last_heartbeat_at timestamptz NOT NULL DEFAULT clock_timestamp(), ended_at timestamptz,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,controller_id,id), UNIQUE (tenant_id,warehouse_id,controller_id,session_key),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id) REFERENCES automation.controller(tenant_id,warehouse_id,id)
);
CREATE UNIQUE INDEX automation_one_open_session_idx
    ON automation.connection_session(tenant_id,warehouse_id,controller_id) WHERE ended_at IS NULL;

CREATE TABLE automation.command (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    controller_id bigint NOT NULL, station_id bigint NOT NULL, address_id bigint NOT NULL, config_revision bigint NOT NULL,
    kind varchar(8) NOT NULL CHECK (kind IN ('PTL','SORT','PRINT')),
    status varchar(24) NOT NULL CHECK (status IN ('CREATED','QUEUED','DISPATCHED','ACKNOWLEDGED','BUSINESS_CONFIRMED',
        'FAILED','TIMED_OUT','CANCELLED','OUTCOME_UNKNOWN')),
    task_id bigint, task_version bigint CHECK (task_version>=0), quantity numeric(24,6) CHECK (quantity>0),
    carton_id bigint, destination_code varchar(60), label_id bigint, reprint_of bigint,
    queue_until timestamptz NOT NULL, lease_until timestamptz,
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,controller_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id,station_id,address_id)
        REFERENCES automation.device_address(tenant_id,warehouse_id,controller_id,station_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id,config_revision)
        REFERENCES automation.adapter_configuration(tenant_id,warehouse_id,controller_id,revision),
    FOREIGN KEY (tenant_id,warehouse_id,task_id) REFERENCES task.work_task(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,carton_id) REFERENCES packing.carton(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,label_id) REFERENCES packing.label_request(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,reprint_of) REFERENCES automation.command(tenant_id,warehouse_id,id),
    CHECK ((kind='PTL')=(task_id IS NOT NULL AND task_version IS NOT NULL AND quantity IS NOT NULL)),
    CHECK ((kind='SORT')=(carton_id IS NOT NULL AND destination_code IS NOT NULL)),
    CHECK ((kind='PRINT')=(label_id IS NOT NULL)),
    CHECK (reprint_of IS NULL OR kind='PRINT')
);
CREATE INDEX automation_dispatch_idx ON automation.command(tenant_id,warehouse_id,controller_id,status,id);
CREATE INDEX automation_expiry_idx ON automation.command(tenant_id,warehouse_id,status,lease_until,queue_until);
CREATE UNIQUE INDEX automation_live_ptl_task ON automation.command(tenant_id,warehouse_id,task_id)
    WHERE kind='PTL' AND status IN ('QUEUED','DISPATCHED','ACKNOWLEDGED','OUTCOME_UNKNOWN');
CREATE UNIQUE INDEX automation_one_carton_route ON automation.command(tenant_id,warehouse_id,carton_id)
    WHERE kind='SORT' AND status IN ('QUEUED','DISPATCHED','ACKNOWLEDGED','BUSINESS_CONFIRMED','OUTCOME_UNKNOWN');
CREATE UNIQUE INDEX automation_one_initial_print ON automation.command(tenant_id,warehouse_id,label_id)
    WHERE kind='PRINT' AND reprint_of IS NULL;
CREATE UNIQUE INDEX automation_one_reprint ON automation.command(tenant_id,warehouse_id,reprint_of) WHERE reprint_of IS NOT NULL;

CREATE TABLE automation.command_attempt (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, controller_id bigint NOT NULL,
    command_id bigint NOT NULL, session_id bigint NOT NULL, lease_until timestamptz NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,command_id),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id,command_id) REFERENCES automation.command(tenant_id,warehouse_id,controller_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id,session_id) REFERENCES automation.connection_session(tenant_id,warehouse_id,controller_id,id)
);

CREATE TABLE automation.device_event (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, controller_id bigint NOT NULL,
    message_key uuid NOT NULL, session_id bigint, command_id bigint,
    kind varchar(24) NOT NULL CHECK (kind IN ('HEARTBEAT','ACK','PICK','SHORT_PICK','CARTON_SCAN','SORTED','PRINT_FAILED','MALFORMED')),
    quantity numeric(24,6) CHECK (quantity>0),
    status varchar(8) NOT NULL CHECK (status IN ('ACCEPTED','REJECTED')),
    reason_code varchar(40) NOT NULL, fingerprint char(64) NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,controller_id,message_key),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id) REFERENCES automation.controller(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id,command_id) REFERENCES automation.command(tenant_id,warehouse_id,controller_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id,session_id) REFERENCES automation.connection_session(tenant_id,warehouse_id,controller_id,id)
);
CREATE INDEX automation_device_event_timeline ON automation.device_event(tenant_id,warehouse_id,controller_id,id DESC);

CREATE TABLE automation.acknowledgement (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, command_id bigint NOT NULL, device_event_id bigint NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,command_id), UNIQUE (tenant_id,warehouse_id,device_event_id),
    FOREIGN KEY (tenant_id,warehouse_id,command_id) REFERENCES automation.command(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,device_event_id) REFERENCES automation.device_event(tenant_id,warehouse_id,id)
);

CREATE TABLE automation.pick_application (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, command_id bigint NOT NULL, device_event_id bigint NOT NULL,
    business_record_id bigint NOT NULL, actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,command_id), UNIQUE (tenant_id,warehouse_id,device_event_id),
    FOREIGN KEY (tenant_id,warehouse_id,command_id) REFERENCES automation.command(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,device_event_id) REFERENCES automation.device_event(tenant_id,warehouse_id,id)
);

CREATE TABLE automation.command_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, command_id bigint NOT NULL,
    status varchar(24) NOT NULL, reason_code varchar(40) NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id,command_id) REFERENCES automation.command(tenant_id,warehouse_id,id)
);
CREATE INDEX automation_history_command_idx ON automation.command_history(tenant_id,warehouse_id,command_id,id);

CREATE TABLE automation.exception (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, controller_id bigint NOT NULL,
    command_id bigint, device_event_id bigint, session_id bigint,
    code varchar(40) NOT NULL, evidence_key varchar(100) NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,controller_id,evidence_key),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id) REFERENCES automation.controller(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id,command_id) REFERENCES automation.command(tenant_id,warehouse_id,controller_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,device_event_id) REFERENCES automation.device_event(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,controller_id,session_id) REFERENCES automation.connection_session(tenant_id,warehouse_id,controller_id,id)
);

CREATE VIEW automation.controller_status AS
SELECT c.id,c.tenant_id,c.warehouse_id,c.code,c.kind,c.status,c.version,c.service_account_id,
       a.protocol,a.heartbeat_seconds,a.acknowledgement_seconds,a.queue_seconds,
       s.last_heartbeat_at,
       CASE WHEN c.status<>'ENABLED' THEN c.status WHEN s.id IS NULL THEN 'DISCONNECTED'
            WHEN s.last_heartbeat_at<=clock_timestamp()-a.heartbeat_seconds*2*interval '1 second' THEN 'STALE'
            ELSE 'CONNECTED' END AS connection_status
FROM automation.controller c
JOIN automation.adapter_configuration a ON (a.tenant_id,a.warehouse_id,a.controller_id,a.revision)
    =(c.tenant_id,c.warehouse_id,c.id,c.version)
LEFT JOIN automation.connection_session s ON (s.tenant_id,s.warehouse_id,s.controller_id)=(c.tenant_id,c.warehouse_id,c.id)
    AND s.ended_at IS NULL;

CREATE VIEW automation.print_request AS
SELECT id,tenant_id,warehouse_id,controller_id,station_id,label_id,reprint_of,status,version,correlation_id,created_at
FROM automation.command WHERE kind='PRINT';

INSERT INTO iam.permission_master(code,name,global_only) VALUES
    ('automation.read','View scoped automation gateway',false),
    ('automation.manage','Manage automation registrations and policies',false),
    ('automation.dispatch','Queue simulator commands',false),
    ('automation.simulate','Operate a scoped WarehouseOS simulator',false),
    ('automation.device','Connect a registered automation service identity',false),
    ('automation.review','Review and apply authenticated PTL evidence',false),
    ('automation.diagnose','Investigate scoped automation exceptions',false);
INSERT INTO iam.role_permission(role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE p.code LIKE 'automation.%' AND p.code<>'automation.device'
    AND r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN','WAREHOUSE_MANAGER')
ON CONFLICT DO NOTHING;

GRANT SELECT ON ALL TABLES IN SCHEMA automation TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA automation TO warehouse_runtime;
GRANT INSERT ON automation.controller,automation.adapter_configuration,automation.station,automation.device_address,
    automation.routing_rule,automation.connection_session,automation.command,automation.command_attempt,automation.device_event,
    automation.acknowledgement,automation.pick_application,automation.command_history,automation.exception TO warehouse_runtime;
GRANT UPDATE(status,version,service_account_id) ON automation.controller TO warehouse_runtime;
GRANT UPDATE(status,version) ON automation.station TO warehouse_runtime;
GRANT UPDATE(last_heartbeat_at,ended_at) ON automation.connection_session TO warehouse_runtime;
GRANT UPDATE(status,version,lease_until) ON automation.command TO warehouse_runtime;
