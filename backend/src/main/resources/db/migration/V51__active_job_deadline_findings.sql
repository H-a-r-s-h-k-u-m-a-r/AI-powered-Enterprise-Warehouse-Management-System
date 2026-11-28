CREATE OR REPLACE VIEW monitoring.operational_finding AS
SELECT * FROM monitoring.finding
UNION ALL
SELECT (d.id<<5)+16,d.tenant_id,d.warehouse_id,'INVENTORY_RECONCILIATION_DISCREPANCY',
    'reconciliation_detail',d.id,'WARNING',d.created_at,s.correlation_id
FROM inventory.reconciliation_detail d
JOIN inventory.reconciliation_session s ON (s.tenant_id,s.warehouse_id,s.id)=(d.tenant_id,d.warehouse_id,d.session_id)
WHERE s.status NOT IN ('RESOLVED','MATCHED')
UNION ALL
SELECT (e.id<<5)+17,e.tenant_id,e.warehouse_id,'JOB_TIMED_OUT','execution',e.id,'ERROR',e.deadline_at,e.correlation_id
FROM scheduler.job_execution e
WHERE e.status IN ('RUNNING','CANCEL_REQUESTED') AND e.deadline_at<=statement_timestamp();
