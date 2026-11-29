CREATE VIEW diagnostics.replenishment_dependency WITH (security_barrier=true) AS
SELECT r.wave_id,'UNFULFILLED_REPLENISHMENT'::text AS code,'replenishment'::text AS entity_type,
       r.id AS reference_id,r.created_at AS observed_at,r.correlation_id
FROM replenishment.request r
JOIN diagnostics.active_scope() scope ON (scope.tenant_id,scope.warehouse_id)=(r.tenant_id,r.warehouse_id)
WHERE r.status<>'CANCELLED' AND NOT EXISTS (
    SELECT 1 FROM replenishment.confirmation c
    WHERE (c.tenant_id,c.warehouse_id,c.request_id)=(r.tenant_id,r.warehouse_id,r.id)
);

COMMENT ON VIEW diagnostics.replenishment_dependency IS 'Outstanding replenishment without posted arrival in the authorized warehouse';

INSERT INTO workbench.approved_relation(name,source_relation,permission,description) VALUES
    ('replenishment_dependency','replenishment.request','execution.read','Outstanding assigned replenishment without arrival evidence');

UPDATE workbench.diagnostic_template
SET relation_name='replenishment_dependency'
WHERE code='REPLENISHMENT_DEPENDENCY';

GRANT SELECT ON diagnostics.replenishment_dependency TO warehouse_diagnostics;
