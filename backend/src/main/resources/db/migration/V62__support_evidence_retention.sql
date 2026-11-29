CREATE INDEX support_evidence_retention ON support.evidence(tenant_id,warehouse_id,observed_at,id)
    WHERE facts<>'{}'::jsonb;

CREATE FUNCTION support.redact_expired_evidence(p_tenant bigint,p_warehouse bigint)
RETURNS bigint LANGUAGE sql SECURITY DEFINER SET search_path=pg_catalog
AS $retention$
    WITH expired AS (
        SELECT id FROM support.evidence WHERE tenant_id=p_tenant AND warehouse_id=p_warehouse
        AND observed_at<statement_timestamp()-interval '90 days' AND facts<>'{}'::jsonb
        ORDER BY observed_at,id LIMIT 250
    ), redacted AS (
        UPDATE support.evidence e SET facts='{}'::jsonb
        FROM expired WHERE e.id=expired.id AND e.tenant_id=p_tenant AND e.warehouse_id=p_warehouse RETURNING e.id
    )
    SELECT count(*) FROM redacted
$retention$;
REVOKE ALL ON FUNCTION support.redact_expired_evidence(bigint,bigint) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION support.redact_expired_evidence(bigint,bigint) TO warehouse_runtime;
