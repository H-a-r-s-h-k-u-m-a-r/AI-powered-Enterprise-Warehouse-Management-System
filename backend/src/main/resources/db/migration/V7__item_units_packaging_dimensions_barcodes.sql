CREATE TABLE master.item_uom (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    item_id bigint NOT NULL,
    code varchar(16) NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9._-]{0,15}$'),
    name varchar(160) NOT NULL CHECK (btrim(name) <> ''),
    base_factor numeric(18,6) NOT NULL CHECK (base_factor > 0),
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, item_id, code),
    UNIQUE (tenant_id, item_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES master.item_master(tenant_id, id)
);

CREATE TABLE master.item_packaging (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    item_id bigint NOT NULL,
    kind varchar(6) NOT NULL CHECK (kind IN ('EACH', 'INNER', 'CASE', 'PALLET')),
    uom_id bigint,
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, item_id, kind),
    UNIQUE (tenant_id, item_id, uom_id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES master.item_master(tenant_id, id),
    FOREIGN KEY (tenant_id, item_id, uom_id) REFERENCES master.item_uom(tenant_id, item_id, id),
    CHECK ((kind = 'EACH') = (uom_id IS NULL))
);

CREATE TABLE master.item_dimension (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    item_id bigint NOT NULL,
    kind varchar(6) NOT NULL CHECK (kind IN ('EACH', 'INNER', 'CASE', 'PALLET')),
    length_mm numeric(18,6) NOT NULL CHECK (length_mm > 0),
    width_mm numeric(18,6) NOT NULL CHECK (width_mm > 0),
    height_mm numeric(18,6) NOT NULL CHECK (height_mm > 0),
    weight_g numeric(18,6) NOT NULL CHECK (weight_g > 0),
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, item_id, kind),
    FOREIGN KEY (tenant_id, item_id) REFERENCES master.item_master(tenant_id, id)
);

CREATE TABLE master.item_barcode (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    item_id bigint NOT NULL,
    kind varchar(8) NOT NULL CHECK (kind IN ('UPC', 'EAN', 'OTHER')),
    value varchar(80) NOT NULL CHECK (value ~ '^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$'),
    canonical_value text GENERATED ALWAYS AS (
        CASE WHEN kind IN ('UPC', 'EAN') THEN 'GTIN:' || lpad(value, 14, '0')
             ELSE 'OTHER:' || upper(value) END
    ) STORED,
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, canonical_value),
    FOREIGN KEY (tenant_id, item_id) REFERENCES master.item_master(tenant_id, id),
    CHECK (kind = 'OTHER' OR kind = 'UPC' AND value ~ '^[0-9]{12}$'
           OR kind = 'EAN' AND value ~ '^([0-9]{8}|[0-9]{13})$')
);

CREATE INDEX item_barcode_item_idx ON master.item_barcode (tenant_id, item_id, id);

GRANT SELECT, INSERT, UPDATE ON master.item_uom, master.item_packaging, master.item_dimension,
    master.item_barcode TO warehouse_runtime;
GRANT USAGE ON SEQUENCE master.item_uom_id_seq, master.item_packaging_id_seq, master.item_dimension_id_seq,
    master.item_barcode_id_seq TO warehouse_runtime;
