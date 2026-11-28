CREATE TABLE transport.document (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    load_id bigint NOT NULL, shipment_id bigint,
    document_type varchar(24) NOT NULL CHECK (document_type IN ('LOAD_MANIFEST','CARTON_MANIFEST','PACKING_LIST',
          'SHIPMENT_SUMMARY','DISPATCH_SUMMARY','BILL_OF_LADING_DRAFT')),
    revision bigint NOT NULL CHECK (revision>0),
    load_version bigint NOT NULL CHECK (load_version>=0),
    evidence_digest char(64) NOT NULL,
    content text NOT NULL CHECK (btrim(content)<>''),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE NULLS NOT DISTINCT (tenant_id,warehouse_id,load_id,shipment_id,document_type,revision),
    FOREIGN KEY (tenant_id,warehouse_id,load_id) REFERENCES loading.load_header(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,shipment_id) REFERENCES shipping.shipment(tenant_id,warehouse_id,id)
);
CREATE TABLE transport.dispatch (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    load_id bigint NOT NULL, visit_id bigint NOT NULL, closure_id bigint NOT NULL, gate_id bigint NOT NULL,
    manifest_id bigint, carrier_id bigint NOT NULL, trailer_id bigint NOT NULL, route_code varchar(60),
    departed_at timestamptz NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    UNIQUE (tenant_id,warehouse_id,load_id), UNIQUE (tenant_id,warehouse_id,visit_id),
    FOREIGN KEY (tenant_id,warehouse_id,load_id) REFERENCES loading.load_header(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,visit_id) REFERENCES yard.trailer_visit(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,closure_id) REFERENCES loading.closure(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,gate_id) REFERENCES yard.gate(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,manifest_id) REFERENCES transport.document(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,trailer_id) REFERENCES yard.trailer(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,carrier_id) REFERENCES master.carrier_master(tenant_id,id)
);
GRANT SELECT,INSERT ON transport.document,transport.dispatch TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA transport TO warehouse_runtime;
