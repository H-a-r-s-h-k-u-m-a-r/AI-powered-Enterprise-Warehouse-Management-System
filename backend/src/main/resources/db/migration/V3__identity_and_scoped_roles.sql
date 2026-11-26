CREATE SCHEMA iam;

ALTER TABLE tenant.company_master ADD CONSTRAINT company_id_tenant_unique UNIQUE (id, tenant_id);
ALTER TABLE facility.warehouse_master ADD CONSTRAINT warehouse_id_company_unique UNIQUE (id, company_id);

CREATE TABLE iam.user_profile (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    issuer varchar(512) NOT NULL CHECK (issuer <> ''),
    subject varchar(255) NOT NULL CHECK (subject <> ''),
    display_name varchar(120) NOT NULL CHECK (display_name ~ '[^[:space:]]'),
    kind varchar(12) NOT NULL DEFAULT 'PERSON' CHECK (kind IN ('PERSON', 'SERVICE')),
    enabled boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (issuer, subject),
    UNIQUE (id, kind)
);

CREATE TABLE iam.role_master (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code varchar(40) NOT NULL UNIQUE CHECK (code ~ '^[A-Z][A-Z0-9_]{0,39}$'),
    name varchar(120) NOT NULL CHECK (name ~ '[^[:space:]]'),
    scope varchar(12) NOT NULL CHECK (scope IN ('GLOBAL', 'TENANT', 'WAREHOUSE')),
    system_role boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (id, scope)
);

CREATE TABLE iam.permission_master (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code varchar(80) NOT NULL UNIQUE CHECK (code ~ '^[a-z][a-z0-9_.]*$'),
    name varchar(120) NOT NULL CHECK (name ~ '[^[:space:]]'),
    global_only boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE iam.role_permission (
    role_id bigint NOT NULL REFERENCES iam.role_master(id) ON DELETE CASCADE,
    permission_id bigint NOT NULL REFERENCES iam.permission_master(id),
    granted_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (role_id, permission_id)
);
CREATE INDEX role_permission_permission_idx ON iam.role_permission (permission_id);

CREATE TABLE iam.user_tenant (
    user_id bigint NOT NULL REFERENCES iam.user_profile(id) ON DELETE CASCADE,
    tenant_id bigint NOT NULL REFERENCES tenant.tenant_master(id),
    assigned_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, tenant_id)
);
CREATE INDEX user_tenant_tenant_idx ON iam.user_tenant (tenant_id, user_id);

CREATE TABLE iam.user_warehouse (
    user_id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    assigned_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, warehouse_id),
    UNIQUE (user_id, tenant_id, warehouse_id),
    FOREIGN KEY (user_id, tenant_id) REFERENCES iam.user_tenant(user_id, tenant_id),
    FOREIGN KEY (company_id, tenant_id) REFERENCES tenant.company_master(id, tenant_id),
    FOREIGN KEY (warehouse_id, company_id) REFERENCES facility.warehouse_master(id, company_id)
);
CREATE INDEX user_warehouse_company_idx ON iam.user_warehouse (company_id, tenant_id);
CREATE INDEX user_warehouse_warehouse_idx ON iam.user_warehouse (warehouse_id, company_id);

CREATE TABLE iam.user_role (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES iam.user_profile(id) ON DELETE CASCADE,
    role_id bigint NOT NULL,
    scope varchar(12) NOT NULL,
    tenant_id bigint,
    warehouse_id bigint,
    granted_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE NULLS NOT DISTINCT (user_id, role_id, tenant_id, warehouse_id),
    FOREIGN KEY (role_id, scope) REFERENCES iam.role_master(id, scope),
    FOREIGN KEY (user_id, tenant_id) REFERENCES iam.user_tenant(user_id, tenant_id),
    FOREIGN KEY (user_id, tenant_id, warehouse_id) REFERENCES iam.user_warehouse(user_id, tenant_id, warehouse_id),
    CHECK ((scope = 'GLOBAL' AND tenant_id IS NULL AND warehouse_id IS NULL) OR
           (scope = 'TENANT' AND tenant_id IS NOT NULL AND warehouse_id IS NULL) OR
           (scope = 'WAREHOUSE' AND tenant_id IS NOT NULL AND warehouse_id IS NOT NULL))
);
CREATE INDEX user_role_role_idx ON iam.user_role (role_id, scope);
CREATE INDEX user_role_tenant_idx ON iam.user_role (user_id, tenant_id, warehouse_id);

CREATE TABLE iam.service_account (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id bigint NOT NULL UNIQUE,
    kind varchar(12) NOT NULL DEFAULT 'SERVICE' CHECK (kind = 'SERVICE'),
    client_id varchar(255) NOT NULL UNIQUE CHECK (client_id <> ''),
    enabled boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (user_id, kind) REFERENCES iam.user_profile(id, kind)
);

INSERT INTO iam.permission_master (code, name, global_only) VALUES
    ('catalog.read', 'View enterprise catalog', false),
    ('catalog.write', 'Change enterprise catalog', false),
    ('iam.manage', 'Manage identities and grants', true),
    ('audit.read', 'Read audit history', false),
    ('wms.inbound.manage', 'Manage inbound operations', false),
    ('wms.inventory.manage', 'Manage inventory', false),
    ('wms.outbound.manage', 'Manage outbound operations', false),
    ('wms.wave.plan', 'Plan and allocate waves', false),
    ('ai.copilot.use', 'Use the Warehouse Copilot', false),
    ('ai.diagnostics.read', 'Read approved incident diagnostics', false),
    ('ai.recovery.execute', 'Execute approved incident recovery', false);

INSERT INTO iam.role_master (code, name, scope, system_role) VALUES
    ('PLATFORM_ADMIN', 'Platform administrator', 'GLOBAL', true),
    ('TENANT_ADMIN', 'Tenant administrator', 'TENANT', true),
    ('WAREHOUSE_MANAGER', 'Warehouse manager', 'WAREHOUSE', true),
    ('WAREHOUSE_VIEWER', 'Warehouse viewer', 'WAREHOUSE', true),
    ('TENANT_AUDITOR', 'Tenant auditor', 'TENANT', true);

INSERT INTO iam.role_permission (role_id, permission_id)
SELECT role.id, permission.id FROM iam.role_master role CROSS JOIN iam.permission_master permission
WHERE (role.code = 'PLATFORM_ADMIN' AND permission.code IN ('catalog.read', 'catalog.write', 'iam.manage', 'audit.read'))
   OR (role.code = 'TENANT_ADMIN' AND permission.code IN ('catalog.read', 'catalog.write', 'audit.read'))
   OR (role.code = 'WAREHOUSE_MANAGER' AND permission.code IN ('catalog.read', 'catalog.write', 'audit.read'))
   OR (role.code = 'WAREHOUSE_VIEWER' AND permission.code = 'catalog.read')
   OR (role.code = 'TENANT_AUDITOR' AND permission.code IN ('catalog.read', 'audit.read'));
