CREATE VIEW diagnostics.missing_pick_task WITH (security_barrier=true) AS
SELECT a.wave_id,'MISSING_PICK_TASK'::text AS code,'allocation'::text AS entity_type,
       a.id AS reference_id,a.created_at AS observed_at,a.correlation_id
FROM picking.effective_allocation a
JOIN diagnostics.active_scope() scope ON (scope.tenant_id,scope.warehouse_id)=(a.tenant_id,a.warehouse_id)
WHERE a.active AND a.committed_quantity>0 AND NOT EXISTS (
    SELECT 1 FROM wave.pick_detail p JOIN task.work_task t
        ON (t.tenant_id,t.warehouse_id,t.id)=(p.tenant_id,p.warehouse_id,p.task_id)
    WHERE (p.tenant_id,p.warehouse_id,p.allocation_id)=(a.tenant_id,a.warehouse_id,a.id) AND t.task_type='PICK'
);

COMMENT ON VIEW diagnostics.missing_pick_task IS 'Scoped committed allocations with no pick task';

INSERT INTO workbench.approved_relation(name,source_relation,permission,description) VALUES
    ('missing_pick_task','picking.effective_allocation','execution.read','Committed allocations without pick task evidence');

UPDATE workbench.diagnostic_template SET relation_name='missing_pick_task' WHERE code='MISSING_PICK_TASK';

GRANT SELECT ON diagnostics.missing_pick_task TO warehouse_diagnostics;
