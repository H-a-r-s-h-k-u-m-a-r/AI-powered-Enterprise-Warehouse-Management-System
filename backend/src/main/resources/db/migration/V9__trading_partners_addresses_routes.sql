CREATE TABLE master.address_master (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL REFERENCES tenant.tenant_master(id),
    code varchar(60) NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9._-]{0,59}$'),
    name varchar(160) NOT NULL CHECK (btrim(name) <> ''),
    line1 varchar(200) NOT NULL CHECK (btrim(line1) <> ''),
    line2 varchar(200),
    city varchar(120) NOT NULL CHECK (btrim(city) <> ''),
    region varchar(120),
    postal_code varchar(30),
    country_code varchar(2) NOT NULL CHECK (country_code ~ '^[A-Z]{2}$'),
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id)
);

CREATE TABLE master.supplier_master (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL REFERENCES tenant.tenant_master(id),
    code varchar(60) NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9._-]{0,59}$'),
    name varchar(160) NOT NULL CHECK (btrim(name) <> ''),
    address_id bigint,
    contact_name varchar(160),
    email varchar(254),
    phone varchar(40),
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, address_id) REFERENCES master.address_master(tenant_id, id)
);

CREATE INDEX supplier_address_idx ON master.supplier_master (tenant_id, address_id);

CREATE TABLE master.customer_master (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL REFERENCES tenant.tenant_master(id),
    code varchar(60) NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9._-]{0,59}$'),
    name varchar(160) NOT NULL CHECK (btrim(name) <> ''),
    address_id bigint,
    contact_name varchar(160),
    email varchar(254),
    phone varchar(40),
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, address_id) REFERENCES master.address_master(tenant_id, id)
);

CREATE INDEX customer_address_idx ON master.customer_master (tenant_id, address_id);

CREATE TABLE master.carrier_master (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL REFERENCES tenant.tenant_master(id),
    code varchar(60) NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9._-]{0,59}$'),
    name varchar(160) NOT NULL CHECK (btrim(name) <> ''),
    address_id bigint,
    contact_name varchar(160),
    email varchar(254),
    phone varchar(40),
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, address_id) REFERENCES master.address_master(tenant_id, id)
);

CREATE INDEX carrier_address_idx ON master.carrier_master (tenant_id, address_id);

CREATE TABLE master.store_master (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL REFERENCES tenant.tenant_master(id),
    code varchar(60) NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9._-]{0,59}$'),
    name varchar(160) NOT NULL CHECK (btrim(name) <> ''),
    address_id bigint,
    contact_name varchar(160),
    email varchar(254),
    phone varchar(40),
    customer_id bigint NOT NULL,
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, address_id) REFERENCES master.address_master(tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES master.customer_master(tenant_id, id)
);

CREATE INDEX store_address_idx ON master.store_master (tenant_id, address_id);

CREATE TABLE master.route_master (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL REFERENCES tenant.tenant_master(id),
    code varchar(60) NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9._-]{0,59}$'),
    name varchar(160) NOT NULL CHECK (btrim(name) <> ''),
    origin_address_id bigint NOT NULL,
    destination_address_id bigint NOT NULL,
    carrier_id bigint,
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, origin_address_id) REFERENCES master.address_master(tenant_id, id),
    FOREIGN KEY (tenant_id, destination_address_id) REFERENCES master.address_master(tenant_id, id),
    FOREIGN KEY (tenant_id, carrier_id) REFERENCES master.carrier_master(tenant_id, id),
    CHECK (origin_address_id <> destination_address_id)
);

CREATE INDEX store_customer_idx ON master.store_master (tenant_id, customer_id);
CREATE INDEX route_origin_idx ON master.route_master (tenant_id, origin_address_id);
CREATE INDEX route_destination_idx ON master.route_master (tenant_id, destination_address_id);
CREATE INDEX route_carrier_idx ON master.route_master (tenant_id, carrier_id);

INSERT INTO iam.permission_master (code, name, global_only) VALUES
    ('master.partner.read', 'Read trading partners and routes', false),
    ('master.partner.write', 'Maintain trading partners and routes', false);

INSERT INTO iam.role_permission (role_id, permission_id)
SELECT role.id, permission.id FROM iam.role_master role CROSS JOIN iam.permission_master permission
WHERE role.code IN ('PLATFORM_ADMIN', 'TENANT_ADMIN', 'TENANT_AUDITOR')
  AND permission.code IN ('master.partner.read', 'master.partner.write')
  AND (role.code <> 'TENANT_AUDITOR' OR permission.code = 'master.partner.read');

GRANT SELECT, INSERT, UPDATE ON master.address_master, master.supplier_master, master.customer_master,
    master.store_master, master.carrier_master, master.route_master TO warehouse_runtime;
GRANT USAGE ON SEQUENCE master.address_master_id_seq, master.supplier_master_id_seq,
    master.customer_master_id_seq, master.store_master_id_seq, master.carrier_master_id_seq,
    master.route_master_id_seq TO warehouse_runtime;
