CREATE TABLE monitoring.operational_log_archive (LIKE monitoring.operational_log INCLUDING DEFAULTS INCLUDING CONSTRAINTS);
ALTER TABLE monitoring.operational_log_archive ADD PRIMARY KEY (id);
ALTER TABLE monitoring.operational_log_archive ADD COLUMN archived_at timestamptz NOT NULL DEFAULT clock_timestamp();
GRANT SELECT ON monitoring.operational_log_archive TO warehouse_runtime;

CREATE FUNCTION monitoring.archive_logs(p_tenant bigint,p_warehouse bigint,p_days integer)
RETURNS bigint
LANGUAGE sql
SECURITY DEFINER
SET search_path=pg_catalog
AS $archive$
    WITH old AS (
      SELECT id FROM monitoring.operational_log WHERE tenant_id=p_tenant AND warehouse_id=p_warehouse
        AND p_days BETWEEN 30 AND 3650 AND created_at<statement_timestamp()-make_interval(days=>p_days)
      ORDER BY created_at,id LIMIT 200 FOR UPDATE SKIP LOCKED
    ), moved AS (
      DELETE FROM monitoring.operational_log l USING old WHERE l.id=old.id RETURNING l.*
    ), archived AS (
      INSERT INTO monitoring.operational_log_archive SELECT moved.*,clock_timestamp() FROM moved RETURNING id
    )
    SELECT count(*) FROM archived
$archive$;
REVOKE ALL ON FUNCTION monitoring.archive_logs(bigint,bigint,integer) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION monitoring.archive_logs(bigint,bigint,integer) TO warehouse_runtime;

CREATE VIEW monitoring.finding AS
WITH facts AS (
    SELECT (e.id<<5)+1 AS id,e.tenant_id,e.warehouse_id,'JOB_NOT_STARTED'::text AS code,'execution'::text AS reference_type,
        e.id AS reference_id,'WARNING'::text AS severity,e.created_at AS observed_at,e.correlation_id
    FROM scheduler.job_execution e WHERE (e.status='QUEUED' AND e.grace_at<statement_timestamp()) OR e.status='MISFIRED'
    UNION ALL
    SELECT (e.id<<5)+2,e.tenant_id,e.warehouse_id,CASE WHEN e.status='TIMED_OUT' THEN 'JOB_TIMED_OUT' ELSE 'JOB_FAILED' END,
        'execution',e.id,'ERROR',e.completed_at,e.correlation_id
    FROM scheduler.job_execution e WHERE e.status IN ('FAILED','TIMED_OUT')
    UNION ALL
    SELECT (e.id<<5)+3,e.tenant_id,e.warehouse_id,'STALE_EXECUTION_LEASE','execution',e.id,'ERROR',
        COALESCE(e.completed_at,e.started_at),e.correlation_id
    FROM scheduler.job_execution e WHERE e.status='STALE' OR e.lease_until<statement_timestamp()
    UNION ALL
    SELECT (h.id<<5)+4,h.tenant_id,h.warehouse_id,'MISSING_HOST_HEARTBEAT','host',h.id,'WARNING',
        COALESCE(h.heartbeat_at,h.created_at),NULL
    FROM scheduler.execution_host h WHERE h.enabled AND COALESCE(h.heartbeat_at,h.created_at)<statement_timestamp()-interval '30 seconds'
    UNION ALL
    SELECT (e.id<<5)+5,e.tenant_id,e.warehouse_id,'UNRESOLVED_JOB_DEPENDENCY','execution',e.id,'WARNING',e.created_at,e.correlation_id
    FROM scheduler.job_execution e WHERE e.status='QUEUED' AND e.grace_at<statement_timestamp()
      AND EXISTS (SELECT 1 FROM scheduler.job_dependency d WHERE d.job_id=e.job_id AND d.active AND
        (SELECT p.status FROM scheduler.job_execution p WHERE p.job_id=d.prerequisite_id ORDER BY p.id DESC LIMIT 1)
        IS DISTINCT FROM 'SUCCEEDED')
    UNION ALL
    SELECT (m.id<<5)+6,m.tenant_id,m.warehouse_id,CASE f.transaction_type
          WHEN 'OUTBOUND_ORDER' THEN 'INBOUND_ORDER_FAILED' WHEN 'ASN' THEN 'INBOUND_ASN_FAILED' ELSE 'INBOUND_MESSAGE_FAILED' END,
        'message',m.id,'ERROR',COALESCE(m.handled_at,m.created_at),m.correlation_id
    FROM integration.message m JOIN integration.interface_definition f ON f.id=m.interface_id
    WHERE m.status IN ('FAILED','DEAD_LETTER','RETRY_WAIT') AND m.error_code IS NOT NULL
    UNION ALL
    SELECT (m.id<<5)+7,m.tenant_id,m.warehouse_id,'INVALID_TRANSFORMATION','message',m.id,'ERROR',
        COALESCE(m.handled_at,m.created_at),m.correlation_id
    FROM integration.message m WHERE m.status<>'PROCESSED' AND m.error_code='INVALID_TRANSFORMATION'
    UNION ALL
    SELECT (l.id<<5)+8,l.tenant_id,l.warehouse_id,l.code,'message',l.message_id,'WARNING',l.created_at,l.correlation_id
    FROM monitoring.operational_log l WHERE l.code='DUPLICATE_EXTERNAL_MESSAGE' AND l.message_id IS NOT NULL
      AND l.created_at>statement_timestamp()-interval '1 day'
    UNION ALL
    SELECT (d.id<<5)+9,d.tenant_id,d.warehouse_id,'OUTBOX_DELIVERY_FAILED','delivery',d.id,'ERROR',d.available_at,e.correlation_id
    FROM event.outbox_delivery d JOIN event.outbox_event e ON e.id=d.event_id
    WHERE d.status IN ('RETRY_WAIT','DEAD_LETTER') AND d.last_error_code IS NOT NULL
    UNION ALL
    SELECT (d.id<<5)+10,d.tenant_id,d.warehouse_id,'MISSING_ACKNOWLEDGEMENT','delivery',d.id,'ERROR',d.available_at,e.correlation_id
    FROM event.outbox_delivery d JOIN event.outbox_event e ON e.id=d.event_id
    WHERE d.status NOT IN ('DELIVERED','ACKNOWLEDGED') AND d.last_error_code='ACK_MISSING'
    UNION ALL
    SELECT (d.id<<5)+11,d.tenant_id,d.warehouse_id,'EXCESSIVE_RETRY_ATTEMPTS','delivery',d.id,'ERROR',d.available_at,e.correlation_id
    FROM event.outbox_delivery d JOIN event.outbox_event e ON e.id=d.event_id
    WHERE d.status='DEAD_LETTER' AND d.attempt_count>1
    UNION ALL
    SELECT (d.id<<5)+12,d.tenant_id,d.warehouse_id,'SHIPMENT_NOT_EXTERNALLY_DELIVERED','delivery',d.id,'WARNING',e.created_at,e.correlation_id
    FROM event.outbox_delivery d JOIN event.outbox_event e ON e.id=d.event_id
    WHERE e.event_type='shipment.confirmed' AND e.created_at<statement_timestamp()-interval '5 minutes'
       AND d.status NOT IN ('DELIVERED','ACKNOWLEDGED')
    UNION ALL
    SELECT (h.id<<5)+13,h.tenant_id,h.warehouse_id,'HEALTH_CHECK_FAILED','health_check',COALESCE(h.check_id,h.id),
        'ERROR',h.observed_at,h.correlation_id
    FROM monitoring.health_result h WHERE h.status='FAIL' AND NOT EXISTS (
      SELECT 1 FROM monitoring.health_result newer WHERE newer.tenant_id=h.tenant_id AND newer.warehouse_id=h.warehouse_id
         AND newer.check_code=h.check_code AND newer.id>h.id)
    UNION ALL
    SELECT (d.id<<5)+14,d.tenant_id,d.warehouse_id,'EXTERNAL_ENDPOINT_UNAVAILABLE','delivery',d.id,'ERROR',d.available_at,e.correlation_id
    FROM event.outbox_delivery d JOIN event.outbox_event e ON e.id=d.event_id
    WHERE d.status IN ('RETRY_WAIT','DEAD_LETTER') AND d.last_error_code IN ('HTTP_UNAVAILABLE','ENDPOINT_UNAVAILABLE')
    UNION ALL
    SELECT (min(d.id)<<5)+15,d.tenant_id,d.warehouse_id,'OUTBOX_BACKLOG','subscription',d.subscription_id,
        'WARNING',min(d.created_at),NULL
    FROM event.outbox_delivery d WHERE d.status IN ('QUEUED','RETRY_WAIT')
    GROUP BY d.tenant_id,d.warehouse_id,d.subscription_id HAVING count(*)>=100
)
SELECT * FROM facts;
GRANT SELECT ON monitoring.finding TO warehouse_runtime;
