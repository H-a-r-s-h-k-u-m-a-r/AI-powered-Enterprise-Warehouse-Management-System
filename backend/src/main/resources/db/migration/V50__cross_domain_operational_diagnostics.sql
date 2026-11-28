CREATE VIEW monitoring.operational_finding AS
SELECT * FROM monitoring.finding
UNION ALL
SELECT (d.id<<5)+16,d.tenant_id,d.warehouse_id,'INVENTORY_RECONCILIATION_DISCREPANCY',
    'reconciliation_detail',d.id,'WARNING',d.created_at,s.correlation_id
FROM inventory.reconciliation_detail d
JOIN inventory.reconciliation_session s ON (s.tenant_id,s.warehouse_id,s.id)=(d.tenant_id,d.warehouse_id,d.session_id)
WHERE s.status NOT IN ('RESOLVED','MATCHED');

GRANT SELECT ON monitoring.operational_finding TO warehouse_runtime;
CREATE INDEX operations_archived_log_scope_idx
    ON monitoring.operational_log_archive(tenant_id,warehouse_id,created_at DESC,id DESC);

CREATE FUNCTION integration.check_external_identity_scope()
RETURNS trigger
LANGUAGE plpgsql
SET search_path=pg_catalog
AS $scope$
BEGIN
    IF NEW.identity_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM iam.service_account a
        JOIN iam.user_warehouse w ON w.user_id=a.user_id
        WHERE a.id=NEW.identity_id AND w.tenant_id=NEW.tenant_id AND w.warehouse_id=NEW.warehouse_id
    ) THEN RAISE EXCEPTION 'The service identity is outside the external system warehouse' USING ERRCODE='23514'; END IF;
    RETURN NEW;
END
$scope$;

CREATE TRIGGER enforce_external_identity_scope BEFORE INSERT OR UPDATE OF identity_id
ON integration.external_system FOR EACH ROW EXECUTE FUNCTION integration.check_external_identity_scope();
