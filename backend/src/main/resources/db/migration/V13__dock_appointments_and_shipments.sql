ALTER TABLE config.receiving_policy ALTER COLUMN under_receipt TYPE varchar(12);

CREATE TABLE inbound.dock_appointment (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    dock_location_id bigint NOT NULL,
    trailer_reference varchar(80) NOT NULL CHECK (btrim(trailer_reference) <> ''),
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    arrived_at timestamptz,
    status varchar(10) NOT NULL CHECK (status IN ('SCHEDULED','ARRIVED','COMPLETED','CANCELLED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    CHECK (starts_at < ends_at),
    CHECK ((arrived_at IS NOT NULL) = (status IN ('ARRIVED', 'COMPLETED'))),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id),
    FOREIGN KEY (warehouse_id, dock_location_id) REFERENCES facility.location_master(warehouse_id, id)
);

CREATE TABLE inbound.inbound_shipment (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    appointment_id bigint,
    asn_id bigint,
    code varchar(80) NOT NULL CHECK (btrim(code) <> ''),
    trailer_reference varchar(80) NOT NULL CHECK (btrim(trailer_reference) <> ''),
    dock_location_id bigint,
    arrived_at timestamptz,
    status varchar(10) NOT NULL CHECK (status IN ('EXPECTED','ARRIVED','COMPLETED','CANCELLED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id, warehouse_id, id),
    UNIQUE (tenant_id, warehouse_id, code),
    CHECK ((arrived_at IS NOT NULL) = (status IN ('ARRIVED', 'COMPLETED'))),
    CHECK (arrived_at IS NULL OR dock_location_id IS NOT NULL),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id),
    FOREIGN KEY (tenant_id, warehouse_id, appointment_id) REFERENCES inbound.dock_appointment(tenant_id, warehouse_id, id),
    FOREIGN KEY (tenant_id, warehouse_id, asn_id) REFERENCES inbound.asn(tenant_id, warehouse_id, id),
    FOREIGN KEY (warehouse_id, dock_location_id) REFERENCES facility.location_master(warehouse_id, id)
);

CREATE INDEX appointments_by_dock_idx ON inbound.dock_appointment
    (tenant_id, warehouse_id, dock_location_id, starts_at, ends_at);
CREATE UNIQUE INDEX one_occupied_dock_idx ON inbound.inbound_shipment (tenant_id, warehouse_id, dock_location_id)
    WHERE status = 'ARRIVED';
CREATE UNIQUE INDEX one_occupied_trailer_idx ON inbound.inbound_shipment (tenant_id, warehouse_id, trailer_reference)
    WHERE status = 'ARRIVED';
CREATE UNIQUE INDEX one_open_appointment_shipment_idx ON inbound.inbound_shipment (tenant_id, warehouse_id, appointment_id)
    WHERE status <> 'CANCELLED' AND appointment_id IS NOT NULL;
CREATE UNIQUE INDEX one_open_asn_shipment_idx ON inbound.inbound_shipment (tenant_id, warehouse_id, asn_id)
    WHERE status <> 'CANCELLED' AND asn_id IS NOT NULL;

GRANT SELECT, INSERT, UPDATE ON inbound.dock_appointment, inbound.inbound_shipment TO warehouse_runtime;
GRANT USAGE ON SEQUENCE inbound.dock_appointment_id_seq, inbound.inbound_shipment_id_seq TO warehouse_runtime;
