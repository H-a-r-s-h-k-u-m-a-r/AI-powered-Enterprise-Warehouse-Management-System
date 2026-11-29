ALTER TABLE scheduler.job_definition DROP CONSTRAINT job_definition_handler_check;
ALTER TABLE scheduler.job_definition ADD CONSTRAINT job_definition_handler_check CHECK (handler IN
    ('HEALTH_CHECK','OUTBOX_DELIVERY','INBOUND_PROCESS','MESSAGE_RETRY','RECONCILIATION','ELIGIBILITY_REFRESH',
     'RESERVATION_EXPIRY','OPERATIONAL_RETENTION','AUTOMATION_MONITOR'));

INSERT INTO iam.permission_master(code,name,global_only) VALUES
    ('automation.monitor','Run the scoped automation monitoring job',false);

CREATE VIEW automation.controller_dashboard AS
SELECT c.*,coalesce(t.pending_count,0) AS pending_count,coalesce(t.failed_count,0) AS failed_count
FROM automation.controller_status c
LEFT JOIN LATERAL (
    SELECT count(*) FILTER (WHERE cmd.status IN ('QUEUED','DISPATCHED','ACKNOWLEDGED','OUTCOME_UNKNOWN')
                               AND (cmd.kind<>'PRINT' OR cmd.status<>'ACKNOWLEDGED')) AS pending_count,
           count(*) FILTER (WHERE cmd.status IN ('FAILED','TIMED_OUT','OUTCOME_UNKNOWN')) AS failed_count
    FROM automation.command cmd WHERE (cmd.tenant_id,cmd.warehouse_id,cmd.controller_id)=(c.tenant_id,c.warehouse_id,c.id)
) t ON true;

CREATE VIEW automation.heartbeat_history AS
SELECT e.id,e.tenant_id,e.warehouse_id,e.controller_id,e.session_id,e.created_at,e.correlation_id,
       c.code,c.connection_status,c.heartbeat_seconds
FROM automation.device_event e JOIN automation.controller_status c ON c.id=e.controller_id
WHERE e.kind='HEARTBEAT' AND e.status='ACCEPTED';

CREATE VIEW diagnostics.automation_controllers WITH (security_barrier=true) AS
SELECT c.id,c.code,c.kind,c.status,c.connection_status,c.last_heartbeat_at,c.heartbeat_seconds,c.pending_count,c.failed_count
FROM automation.controller_dashboard c JOIN diagnostics.active_scope() scope
    ON (scope.tenant_id,scope.warehouse_id)=(c.tenant_id,c.warehouse_id);

CREATE VIEW diagnostics.automation_commands WITH (security_barrier=true) AS
SELECT c.id,c.kind,c.status,c.controller_id,c.station_id,c.address_id,c.task_id,c.lease_until,c.created_at,c.correlation_id
FROM automation.command c JOIN diagnostics.active_scope() scope
    ON (scope.tenant_id,scope.warehouse_id)=(c.tenant_id,c.warehouse_id);

INSERT INTO workbench.approved_relation(name,source_relation,permission,description) VALUES
    ('automation_controllers','automation.controller','automation.diagnose','Scoped connection state and command counts'),
    ('automation_commands','automation.command','automation.diagnose','Scoped command state, delivery deadline and business references');
INSERT INTO workbench.diagnostic_template(code,relation_name,filter_column,filter_value,purpose) VALUES
    ('AUTOMATION_DISCONNECTED','automation_controllers','connection_status','DISCONNECTED','Review controllers with no active simulator session'),
    ('AUTOMATION_PENDING','automation_commands','status','QUEUED','Review simulator commands waiting for delivery'),
    ('AUTOMATION_FAILED','automation_commands','status','FAILED','Review explicit simulator failure reports'),
    ('AUTOMATION_DUPLICATE','automation_findings','code','DUPLICATE_EVENT','Review duplicate device messages acknowledged idempotently'),
    ('AUTOMATION_STATION_FAILURE','automation_findings','code','INVALID_SCAN_STATION','Review inbound events against invalid station assignments'),
    ('AUTOMATION_PTL_STALE','automation_findings','code','PICK_ASSIGNMENT_STALE','Review confirmation rejected because the task or reservation changed');

GRANT SELECT ON automation.controller_dashboard,automation.heartbeat_history TO warehouse_runtime;
GRANT SELECT ON diagnostics.automation_controllers,diagnostics.automation_commands TO warehouse_diagnostics;
