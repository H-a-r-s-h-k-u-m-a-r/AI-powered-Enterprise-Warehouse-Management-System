CREATE TABLE workbench.warehouse_scope (
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    company_id bigint NOT NULL,
    PRIMARY KEY (tenant_id,warehouse_id),
    FOREIGN KEY (company_id,tenant_id) REFERENCES tenant.company_master(id,tenant_id),
    FOREIGN KEY (warehouse_id,company_id) REFERENCES facility.warehouse_master(id,company_id) ON DELETE CASCADE
);

INSERT INTO workbench.warehouse_scope(tenant_id,warehouse_id,company_id)
SELECT w.tenant_id,w.warehouse_id,w.company_id
FROM config.operating_warehouse w
JOIN (
    SELECT tenant_id,warehouse_id FROM workbench.scope_lease
    UNION SELECT tenant_id,warehouse_id FROM workbench.validation
    UNION SELECT tenant_id,warehouse_id FROM workbench.query_history
    UNION SELECT tenant_id,warehouse_id FROM workbench.saved_query
) evidence USING (tenant_id,warehouse_id);

ALTER TABLE workbench.scope_lease DROP CONSTRAINT scope_lease_tenant_id_warehouse_id_fkey,
    ADD FOREIGN KEY (tenant_id,warehouse_id) REFERENCES workbench.warehouse_scope(tenant_id,warehouse_id);
ALTER TABLE workbench.validation DROP CONSTRAINT validation_tenant_id_warehouse_id_fkey,
    ADD FOREIGN KEY (tenant_id,warehouse_id) REFERENCES workbench.warehouse_scope(tenant_id,warehouse_id);
ALTER TABLE workbench.query_history DROP CONSTRAINT query_history_tenant_id_warehouse_id_fkey,
    ADD FOREIGN KEY (tenant_id,warehouse_id) REFERENCES workbench.warehouse_scope(tenant_id,warehouse_id);
ALTER TABLE workbench.saved_query DROP CONSTRAINT saved_query_tenant_id_warehouse_id_fkey,
    ADD FOREIGN KEY (tenant_id,warehouse_id) REFERENCES workbench.warehouse_scope(tenant_id,warehouse_id);

GRANT SELECT,INSERT ON workbench.warehouse_scope TO warehouse_runtime;
