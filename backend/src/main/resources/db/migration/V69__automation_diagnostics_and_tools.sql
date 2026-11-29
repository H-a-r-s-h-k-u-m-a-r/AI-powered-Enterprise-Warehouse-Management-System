INSERT INTO support.category(code,label) VALUES ('AUTOMATION','Warehouse automation');

CREATE VIEW automation.diagnostic_evidence AS
SELECT f.id,f.tenant_id,f.warehouse_id,f.controller_id,f.command_id,f.device_event_id,f.session_id,
       f.code,f.created_at,f.correlation_id,c.code AS controller_code,c.connection_status,
       cmd.status AS command_status,cmd.kind AS command_kind,cmd.lease_until,
       ev.status AS event_status,ev.reason_code,s.last_heartbeat_at,a.id AS acknowledgement_id,
       c.heartbeat_seconds,attempt.session_id AS attempted_session_id
FROM automation.exception f JOIN automation.controller_status c ON c.id=f.controller_id
LEFT JOIN automation.command cmd ON cmd.id=f.command_id
LEFT JOIN automation.device_event ev ON ev.id=f.device_event_id
LEFT JOIN automation.connection_session s ON s.id=f.session_id
LEFT JOIN automation.command_attempt attempt ON attempt.command_id=cmd.id
LEFT JOIN automation.acknowledgement a ON a.command_id=cmd.id;

CREATE VIEW diagnostics.automation_findings WITH (security_barrier=true) AS
SELECT f.id,f.controller_id,f.command_id,f.device_event_id,f.session_id,f.code,f.created_at,f.correlation_id,
       f.controller_code,f.connection_status,f.command_status,f.command_kind,f.lease_until,f.event_status,f.reason_code,
       f.last_heartbeat_at,f.acknowledgement_id,f.heartbeat_seconds,f.attempted_session_id
FROM automation.diagnostic_evidence f JOIN diagnostics.active_scope() scope
    ON (scope.tenant_id,scope.warehouse_id)=(f.tenant_id,f.warehouse_id);

INSERT INTO workbench.approved_relation(name,source_relation,permission,description) VALUES
    ('automation_findings','automation.exception','automation.diagnose','WarehouseOS simulator exceptions with scoped command, event and session evidence');
INSERT INTO workbench.diagnostic_template(code,relation_name,filter_column,filter_value,purpose) VALUES
    ('AUTOMATION_EXCEPTIONS','automation_findings',NULL,NULL,'Review recorded simulator exceptions'),
    ('AUTOMATION_MISSING_ACK','automation_findings','code','MISSING_ACK','Review dispatches with ambiguous outcome after the acknowledgement deadline'),
    ('AUTOMATION_STALE_HEARTBEAT','automation_findings','code','STALE_HEARTBEAT','Review sessions that missed the configured heartbeat window'),
    ('AUTOMATION_ROUTING_REJECTION','automation_findings','code','INVALID_DESTINATION','Review rejected simulator carton routing'),
    ('AUTOMATION_PRINT_FAILURE','automation_findings','code','PRINT_FAILED','Review reported simulator print failures');

GRANT SELECT ON automation.diagnostic_evidence TO warehouse_runtime;
GRANT SELECT ON diagnostics.automation_findings TO warehouse_diagnostics;

INSERT INTO ai.tool_definition(code,description,permission_code,risk,timeout_ms,policy,audit_required) VALUES
    ('AUTOMATION_STATUS','Read scoped simulator controller status','automation.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('AUTOMATION_PENDING','Read scoped pending simulator commands','automation.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('AUTOMATION_HEARTBEATS','Read scoped simulator heartbeat status','automation.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('AUTOMATION_EXCEPTIONS','Read scoped simulator exception evidence','automation.diagnose','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('AUTOMATION_MISSING_ACKS','Read scoped simulator acknowledgement exceptions','automation.diagnose','READ_ONLY',2500,'SIGNED_USER_READ',true);
