INSERT INTO ai.tool_definition(code,description,permission_code,risk,timeout_ms,policy,audit_required)
SELECT entry.code,entry.description,entry.permission,'READ_ONLY',2500,'SIGNED_USER_READ',true
FROM (VALUES
    ('OUTBOUND_ORDERS','Search outbound orders','outbound.read'),
    ('INVENTORY_POSITIONS','Read inventory positions','inventory.read'),
    ('WAVE_PROGRESS','Read wave execution progress','execution.read'),
    ('REPLENISHMENT','Read replenishment requests','execution.read'),
    ('PICK_TASKS','Read pick tasks','execution.read'),
    ('CARTONS','Read packing carton details','execution.read'),
    ('SHIPMENTS','Read shipment status','shipping.read'),
    ('LOADS','Read load status','shipping.read'),
    ('FAILED_JOBS','List failed job executions','console.read'),
    ('JOB_EXECUTIONS','Read job execution evidence','console.read'),
    ('INTEGRATION_TRANSACTIONS','Read inbound integration transaction metadata','integration.read'),
    ('DELIVERY_ATTEMPTS','Read delivery attempt metadata','integration.read'),
    ('WAREHOUSE_HEALTH','Read warehouse health results','console.health.read'),
    ('OPERATIONAL_ALERTS','Read operational alerts','console.read'),
    ('KNOWLEDGE_SEARCH','Search approved knowledge','ai.knowledge.read'),
    ('INVENTORY_DISCREPANCIES','Read inventory reconciliation findings','inventory.reconcile'),
    ('EXECUTION_FINDINGS','Read picking exceptions','execution.read'),
    ('SHIPPING_FINDINGS','Read shipping diagnostic facts','shipping.diagnostics')
) entry(code,description,permission);

CREATE FUNCTION ai.erase_conversation_content(p_tenant bigint,p_warehouse bigint,p_conversation bigint)
RETURNS bigint LANGUAGE sql SECURITY INVOKER SET search_path=pg_catalog
AS $erase$
    WITH scoped AS (
        SELECT id FROM ai.conversation WHERE tenant_id=p_tenant AND warehouse_id=p_warehouse AND id=p_conversation
            AND deleted_at IS NOT NULL
    ), redacted AS (
        UPDATE ai.message m SET content='[removed]',structured=NULL FROM scoped
          WHERE m.tenant_id=p_tenant AND m.warehouse_id=p_warehouse AND m.conversation_id=scoped.id
          RETURNING m.id
    ), removed_evidence AS (
        UPDATE ai.response_evidence e SET evidence=NULL
          FROM ai.request_context r, scoped WHERE e.request_id=r.id AND r.conversation_id=scoped.id
             AND e.tenant_id=p_tenant AND e.warehouse_id=p_warehouse
          RETURNING e.id
    )
    SELECT (SELECT count(*) FROM redacted)+(SELECT count(*) FROM removed_evidence)
$erase$;
REVOKE ALL ON FUNCTION ai.erase_conversation_content(bigint,bigint,bigint) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ai.erase_conversation_content(bigint,bigint,bigint) TO warehouse_runtime;
