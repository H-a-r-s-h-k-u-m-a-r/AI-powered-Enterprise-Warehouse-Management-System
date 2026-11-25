CREATE SCHEMA master;
CREATE SCHEMA config;
CREATE SCHEMA audit;

CREATE TABLE tenant.tenant_master (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code varchar(32) NOT NULL CONSTRAINT tenant_code_format CHECK (code ~ '^[A-Z0-9][A-Z0-9_-]{0,31}$'),
    name varchar(120) NOT NULL CONSTRAINT tenant_name_not_blank CHECK (name ~ '[^[:space:]]'),
    CONSTRAINT tenant_code_unique UNIQUE (code)
);

CREATE TABLE tenant.company_master (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    code varchar(32) NOT NULL CONSTRAINT company_code_format CHECK (code ~ '^[A-Z0-9][A-Z0-9_-]{0,31}$'),
    name varchar(120) NOT NULL CONSTRAINT company_name_not_blank CHECK (name ~ '[^[:space:]]'),
    CONSTRAINT company_tenant_fk FOREIGN KEY (tenant_id) REFERENCES tenant.tenant_master(id) ON DELETE RESTRICT,
    CONSTRAINT company_code_per_tenant UNIQUE (tenant_id, code)
);

CREATE TABLE facility.warehouse_master (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    company_id bigint NOT NULL,
    code varchar(32) NOT NULL CONSTRAINT warehouse_code_format CHECK (code ~ '^[A-Z0-9][A-Z0-9_-]{0,31}$'),
    name varchar(120) NOT NULL CONSTRAINT warehouse_name_not_blank CHECK (name ~ '[^[:space:]]'),
    CONSTRAINT warehouse_company_fk FOREIGN KEY (company_id) REFERENCES tenant.company_master(id) ON DELETE RESTRICT,
    CONSTRAINT warehouse_code_per_company UNIQUE (company_id, code)
);

CREATE TABLE facility.warehouse_zone (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    warehouse_id bigint NOT NULL,
    code varchar(32) NOT NULL CONSTRAINT zone_code_format CHECK (code ~ '^[A-Z0-9][A-Z0-9_-]{0,31}$'),
    name varchar(120) NOT NULL CONSTRAINT zone_name_not_blank CHECK (name ~ '[^[:space:]]'),
    CONSTRAINT zone_warehouse_fk FOREIGN KEY (warehouse_id) REFERENCES facility.warehouse_master(id) ON DELETE RESTRICT,
    CONSTRAINT zone_code_per_warehouse UNIQUE (warehouse_id, code),
    CONSTRAINT zone_warehouse_identity UNIQUE (warehouse_id, id)
);

CREATE TABLE facility.location_master (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    warehouse_id bigint NOT NULL,
    zone_id bigint NOT NULL,
    code varchar(32) NOT NULL CONSTRAINT location_code_format CHECK (code ~ '^[A-Z0-9][A-Z0-9_-]{0,31}$'),
    name varchar(120) NOT NULL CONSTRAINT location_name_not_blank CHECK (name ~ '[^[:space:]]'),
    CONSTRAINT location_warehouse_zone_fk FOREIGN KEY (warehouse_id, zone_id)
        REFERENCES facility.warehouse_zone(warehouse_id, id) ON DELETE RESTRICT,
    CONSTRAINT location_code_per_warehouse UNIQUE (warehouse_id, code)
);

CREATE INDEX location_zone_catalog_idx ON facility.location_master (warehouse_id, zone_id, code);
