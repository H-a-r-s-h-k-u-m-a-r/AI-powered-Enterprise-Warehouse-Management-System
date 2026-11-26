CREATE TABLE master.item_warehouse (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    item_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    company_id bigint NOT NULL,
    pick_mode varchar(8) NOT NULL CHECK (pick_mode IN ('EACH', 'CASE', 'PALLET', 'MIXED')),
    default_zone_id bigint,
    replenishment_enabled boolean NOT NULL,
    min_quantity numeric(18,6) CHECK (min_quantity >= 0),
    max_quantity numeric(18,6) CHECK (max_quantity > 0),
    handling_instructions varchar(500),
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, item_id, warehouse_id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES master.item_master(tenant_id, id),
    FOREIGN KEY (company_id, tenant_id) REFERENCES tenant.company_master(id, tenant_id),
    FOREIGN KEY (warehouse_id, company_id) REFERENCES facility.warehouse_master(id, company_id),
    FOREIGN KEY (warehouse_id, default_zone_id) REFERENCES facility.warehouse_zone(warehouse_id, id),
    CHECK ((min_quantity IS NULL) = (max_quantity IS NULL)),
    CHECK (min_quantity IS NULL OR min_quantity <= max_quantity)
);

CREATE TABLE master.item_storage_rule (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    item_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    company_id bigint NOT NULL,
    code varchar(60) NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9._-]{0,59}$'),
    name varchar(160) NOT NULL CHECK (btrim(name) <> ''),
    zone_id bigint,
    handling varchar(12) NOT NULL CHECK (handling IN ('STANDARD', 'FRAGILE', 'CHILLED', 'FROZEN', 'HAZMAT')),
    min_temp_c numeric(18,6) CHECK (min_temp_c BETWEEN -100 AND 100),
    max_temp_c numeric(18,6) CHECK (max_temp_c BETWEEN -100 AND 100),
    max_stack integer CHECK (max_stack > 0),
    hazmat_allowed boolean NOT NULL,
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, item_id, warehouse_id, code),
    FOREIGN KEY (tenant_id, item_id) REFERENCES master.item_master(tenant_id, id),
    FOREIGN KEY (company_id, tenant_id) REFERENCES tenant.company_master(id, tenant_id),
    FOREIGN KEY (warehouse_id, company_id) REFERENCES facility.warehouse_master(id, company_id),
    FOREIGN KEY (tenant_id, item_id, warehouse_id) REFERENCES master.item_warehouse(tenant_id, item_id, warehouse_id),
    FOREIGN KEY (warehouse_id, zone_id) REFERENCES facility.warehouse_zone(warehouse_id, id),
    CHECK ((min_temp_c IS NULL) = (max_temp_c IS NULL)),
    CHECK (min_temp_c IS NULL OR min_temp_c <= max_temp_c)
);

CREATE INDEX item_warehouse_scope_idx ON master.item_warehouse (tenant_id, warehouse_id, status, item_id);
CREATE INDEX item_warehouse_company_idx ON master.item_warehouse (company_id, tenant_id);
CREATE INDEX item_warehouse_zone_idx ON master.item_warehouse (warehouse_id, default_zone_id);
CREATE INDEX item_storage_rule_zone_idx ON master.item_storage_rule (warehouse_id, zone_id);

INSERT INTO iam.permission_master (code, name, global_only) VALUES
    ('master.warehouse.read', 'Read warehouse item configuration', false),
    ('master.warehouse.write', 'Maintain warehouse item configuration', false);

INSERT INTO iam.role_permission (role_id, permission_id)
SELECT role.id, permission.id FROM iam.role_master role CROSS JOIN iam.permission_master permission
WHERE role.code IN ('PLATFORM_ADMIN', 'TENANT_ADMIN', 'TENANT_AUDITOR', 'WAREHOUSE_MANAGER', 'WAREHOUSE_VIEWER')
  AND (permission.code = 'master.warehouse.read'
       OR permission.code = 'master.warehouse.write' AND role.code IN ('PLATFORM_ADMIN', 'TENANT_ADMIN', 'WAREHOUSE_MANAGER')
       OR permission.code = 'master.item.read' AND role.code IN ('WAREHOUSE_MANAGER', 'WAREHOUSE_VIEWER'));

GRANT SELECT, INSERT, UPDATE ON master.item_warehouse, master.item_storage_rule TO warehouse_runtime;
GRANT USAGE ON SEQUENCE master.item_warehouse_id_seq, master.item_storage_rule_id_seq TO warehouse_runtime;
