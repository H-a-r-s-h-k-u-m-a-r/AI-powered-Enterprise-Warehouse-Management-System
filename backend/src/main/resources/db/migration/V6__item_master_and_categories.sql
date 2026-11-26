CREATE TABLE master.item_category (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL REFERENCES tenant.tenant_master(id),
    code varchar(60) NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9._-]{0,59}$'),
    name varchar(160) NOT NULL CHECK (btrim(name) <> ''),
    description varchar(500),
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id)
);

CREATE TABLE master.item_master (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL REFERENCES tenant.tenant_master(id),
    code varchar(60) NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9._-]{0,59}$'),
    name varchar(160) NOT NULL CHECK (btrim(name) <> ''),
    description varchar(500),
    external_id varchar(100),
    category_id bigint,
    base_uom varchar(16) NOT NULL CHECK (base_uom ~ '^[A-Z0-9][A-Z0-9._-]{0,15}$'),
    lot_controlled boolean NOT NULL,
    serial_controlled boolean NOT NULL,
    expiration_required boolean NOT NULL,
    shelf_life_days integer CHECK (shelf_life_days > 0),
    hazmat boolean NOT NULL,
    temperature_controlled boolean NOT NULL,
    conveyable boolean NOT NULL,
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, external_id),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, category_id) REFERENCES master.item_category(tenant_id, id),
    CHECK (NOT expiration_required OR (lot_controlled AND shelf_life_days IS NOT NULL)),
    CHECK (shelf_life_days IS NULL OR expiration_required)
);

CREATE INDEX item_master_category_idx ON master.item_master (tenant_id, category_id);
CREATE INDEX item_master_status_idx ON master.item_master (tenant_id, status, code);

INSERT INTO iam.permission_master (code, name, global_only) VALUES
    ('master.item.read', 'Read item master data', false),
    ('master.item.write', 'Maintain item master data', false);

INSERT INTO iam.role_permission (role_id, permission_id)
SELECT role.id, permission.id
FROM iam.role_master role CROSS JOIN iam.permission_master permission
WHERE role.code IN ('PLATFORM_ADMIN', 'TENANT_ADMIN', 'TENANT_AUDITOR')
    AND permission.code IN ('master.item.read', 'master.item.write')
    AND (role.code <> 'TENANT_AUDITOR' OR permission.code = 'master.item.read');

GRANT USAGE ON SCHEMA master TO warehouse_runtime;
GRANT SELECT, INSERT, UPDATE ON master.item_category, master.item_master TO warehouse_runtime;
GRANT USAGE ON SEQUENCE master.item_category_id_seq, master.item_master_id_seq TO warehouse_runtime;
