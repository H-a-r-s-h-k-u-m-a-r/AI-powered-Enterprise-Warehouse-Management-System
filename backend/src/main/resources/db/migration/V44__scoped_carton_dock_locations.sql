-- Preserve the execution-location reference for packing and staging. Loaded and
-- shipped cartons use the operating location profile of the assigned dock.
ALTER TABLE packing.carton
    ADD COLUMN execution_location_id bigint GENERATED ALWAYS AS (
        CASE WHEN status IN ('OPEN','SEALED','STAGED') THEN location_id END
    ) STORED,
    ADD COLUMN dock_profile_location_id bigint GENERATED ALWAYS AS (
        CASE WHEN status IN ('LOADED','SHIPPED') THEN location_id END
    ) STORED;

ALTER TABLE packing.carton
    ADD CONSTRAINT carton_execution_location_fk FOREIGN KEY (tenant_id,warehouse_id,execution_location_id)
        REFERENCES task.execution_location(tenant_id,warehouse_id,location_id),
    ADD CONSTRAINT carton_dock_profile_fk FOREIGN KEY (tenant_id,warehouse_id,dock_profile_location_id)
        REFERENCES config.location_profile(tenant_id,warehouse_id,location_id),
    DROP CONSTRAINT carton_tenant_id_warehouse_id_location_id_fkey;
