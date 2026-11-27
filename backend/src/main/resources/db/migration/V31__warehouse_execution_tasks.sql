ALTER TABLE task.work_task DROP CONSTRAINT work_task_task_type_check;
ALTER TABLE task.work_task ADD CHECK (task_type IN ('PUTAWAY','PICK','REPLENISH'));
ALTER TABLE task.work_task DROP CONSTRAINT work_task_status_check;
ALTER TABLE task.work_task ADD CHECK (status IN ('BLOCKED','READY','ASSIGNED','IN_PROGRESS','HELD','COMPLETED','CANCELLED','EXCEPTION'));
ALTER TABLE task.task_status_history DROP CONSTRAINT task_status_history_status_check;
ALTER TABLE task.task_status_history ADD CHECK (status IN ('BLOCKED','READY','ASSIGNED','IN_PROGRESS','HELD','COMPLETED','CANCELLED','EXCEPTION'));
ALTER TABLE task.task_status_history ADD COLUMN correlation_id uuid;
ALTER TABLE task.task_status_history ADD COLUMN previous_status varchar(12);
ALTER TABLE task.task_status_history ADD COLUMN action varchar(24);
ALTER TABLE task.work_task ADD COLUMN hold_from varchar(12);
ALTER TABLE task.work_task ADD CHECK (hold_from IS NULL OR (status='HELD' AND hold_from IN ('READY','ASSIGNED','IN_PROGRESS')));
CREATE INDEX work_task_queue_idx ON task.work_task(tenant_id,warehouse_id,task_type,status,priority,id);
CREATE INDEX work_task_history_idx ON task.task_status_history(tenant_id,warehouse_id,task_id,id DESC);

CREATE TABLE task.execution_dependency (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    task_id bigint NOT NULL,
    prerequisite_id bigint NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,task_id,prerequisite_id),
    CHECK (task_id<>prerequisite_id),
    FOREIGN KEY (tenant_id,warehouse_id,task_id) REFERENCES task.work_task(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,prerequisite_id) REFERENCES task.work_task(tenant_id,warehouse_id,id)
);

CREATE TABLE task.work_group (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL,
    code varchar(80) NOT NULL CHECK (btrim(code)<>''),
    kind varchar(8) NOT NULL CHECK (kind IN ('LIST','BATCH','ZONE')),
    zone_id bigint,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,code),
    CHECK ((kind='ZONE')=(zone_id IS NOT NULL)),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id) REFERENCES wave.wave_header(tenant_id,warehouse_id,id),
    FOREIGN KEY (warehouse_id,zone_id) REFERENCES facility.warehouse_zone(warehouse_id,id)
);
CREATE TABLE task.work_group_member (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    group_id bigint NOT NULL,
    task_id bigint NOT NULL,
    position integer NOT NULL CHECK (position>0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,group_id,position),
    UNIQUE (tenant_id,warehouse_id,group_id,task_id),
    FOREIGN KEY (tenant_id,warehouse_id,group_id) REFERENCES task.work_group(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,task_id) REFERENCES task.work_task(tenant_id,warehouse_id,id)
);

CREATE TABLE task.execution_exception (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    task_id bigint NOT NULL,
    code varchar(40) NOT NULL CHECK (btrim(code)<>''),
    description varchar(500) NOT NULL CHECK (btrim(description)<>''),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id,task_id) REFERENCES task.work_task(tenant_id,warehouse_id,id)
);
CREATE INDEX execution_exception_task_idx ON task.execution_exception(tenant_id,warehouse_id,task_id,id);

REVOKE UPDATE ON task.work_task FROM warehouse_runtime;
GRANT UPDATE (status,assigned_actor_id,priority,version,hold_from) ON task.work_task TO warehouse_runtime;
GRANT SELECT, INSERT ON task.execution_dependency,task.work_group,task.work_group_member,task.execution_exception TO warehouse_runtime;
GRANT USAGE ON SEQUENCE task.execution_dependency_id_seq,task.work_group_id_seq,task.work_group_member_id_seq,
    task.execution_exception_id_seq TO warehouse_runtime;

INSERT INTO iam.permission_master (code,name,global_only) VALUES
    ('execution.read','View execution queues and evidence',false),
    ('execution.assign','Assign execution work and manage groups',false),
    ('execution.replenish','Confirm replenishment',false),
    ('execution.pick','Perform picks',false),
    ('execution.resolve','Resolve execution discrepancies',false),
    ('execution.pack','Pack cartons',false),
    ('execution.reopen','Reopen sealed cartons',false),
    ('execution.reprint','Reprint internal labels',false),
    ('execution.stage','Stage packed cartons',false),
    ('execution.configure','Configure execution locations and packing capacity',false),
    ('execution.diagnostics','View execution diagnostic evidence',false);
INSERT INTO iam.role_permission (role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE p.code LIKE 'execution.%' AND (r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN','WAREHOUSE_MANAGER')
    OR (r.code='WAREHOUSE_VIEWER' AND p.code='execution.read'));
