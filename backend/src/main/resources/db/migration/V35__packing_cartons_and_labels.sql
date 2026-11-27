CREATE SCHEMA packing;
CREATE TABLE packing.station_session (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    station_location_id bigint NOT NULL, order_id bigint NOT NULL,
    status varchar(8) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,id,order_id),
    FOREIGN KEY (tenant_id,warehouse_id,station_location_id) REFERENCES task.execution_location(tenant_id,warehouse_id,location_id),
    FOREIGN KEY (tenant_id,warehouse_id,order_id) REFERENCES outbound.outbound_order(tenant_id,warehouse_id,id)
);
CREATE UNIQUE INDEX packing_one_open_station_idx ON packing.station_session(tenant_id,warehouse_id,station_location_id) WHERE status='OPEN';

CREATE TABLE packing.carton_type (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    code varchar(60) NOT NULL CHECK (btrim(code)<>''),
    length_mm numeric(18,6) NOT NULL CHECK (length_mm>0),
    width_mm numeric(18,6) NOT NULL CHECK (width_mm>0),
    height_mm numeric(18,6) NOT NULL CHECK (height_mm>0),
    tare_g numeric(18,6) NOT NULL CHECK (tare_g>=0),
    max_gross_g numeric(18,6) NOT NULL CHECK (max_gross_g>tare_g),
    max_utilization numeric(7,6) NOT NULL CHECK (max_utilization>0 AND max_utilization<=1),
    hazmat_allowed boolean NOT NULL, active boolean NOT NULL,
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,code),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id)
);
CREATE TABLE packing.item_rule (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, item_id bigint NOT NULL,
    upright_only boolean NOT NULL, fragile boolean NOT NULL,
    hazard_group varchar(40), version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,item_id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id),
    FOREIGN KEY (tenant_id,item_id) REFERENCES master.item_master(tenant_id,id)
);

CREATE TABLE packing.cartonization_plan (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, session_id bigint NOT NULL,
    recommended_type_id bigint,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,session_id) REFERENCES packing.station_session(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,recommended_type_id) REFERENCES packing.carton_type(tenant_id,warehouse_id,id)
);
CREATE TABLE packing.cartonization_line (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, plan_id bigint NOT NULL, pick_confirmation_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    packaging varchar(6) NOT NULL CHECK (packaging IN ('EACH','CASE','PALLET')),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,plan_id,pick_confirmation_id),
    FOREIGN KEY (tenant_id,warehouse_id,plan_id) REFERENCES packing.cartonization_plan(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,pick_confirmation_id) REFERENCES picking.confirmation(tenant_id,warehouse_id,id)
);
CREATE TABLE packing.cartonization_candidate (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, plan_id bigint NOT NULL, carton_type_id bigint NOT NULL,
    type_version bigint NOT NULL, verdict varchar(40) NOT NULL,
    gross_g numeric(30,6), volume_mm3 numeric(38,6), required_length_mm numeric(30,6),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,plan_id,carton_type_id),
    FOREIGN KEY (tenant_id,warehouse_id,plan_id) REFERENCES packing.cartonization_plan(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,carton_type_id) REFERENCES packing.carton_type(tenant_id,warehouse_id,id)
);

CREATE TABLE packing.carton (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    session_id bigint NOT NULL, order_id bigint NOT NULL, lpn_id bigint NOT NULL, carton_type_id bigint NOT NULL,
    carton_type_version bigint NOT NULL, location_id bigint NOT NULL,
    status varchar(8) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','SEALED','STAGED')),
    measured_weight_g numeric(18,6) CHECK (measured_weight_g>0),
    measured_length_mm numeric(18,6) CHECK (measured_length_mm>0),
    measured_width_mm numeric(18,6) CHECK (measured_width_mm>0),
    measured_height_mm numeric(18,6) CHECK (measured_height_mm>0),
    seal_code varchar(80), manual_reason varchar(500),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (status='OPEN' OR (seal_code IS NOT NULL AND measured_weight_g IS NOT NULL AND measured_length_mm IS NOT NULL
       AND measured_width_mm IS NOT NULL AND measured_height_mm IS NOT NULL)),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,lpn_id),
    FOREIGN KEY (tenant_id,warehouse_id,session_id,order_id) REFERENCES packing.station_session(tenant_id,warehouse_id,id,order_id),
    FOREIGN KEY (tenant_id,warehouse_id,carton_type_id) REFERENCES packing.carton_type(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,location_id) REFERENCES task.execution_location(tenant_id,warehouse_id,location_id),
    FOREIGN KEY (tenant_id,warehouse_id,lpn_id) REFERENCES inventory.inventory_lpn(tenant_id,warehouse_id,id)
);
CREATE TABLE packing.carton_content (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    carton_id bigint NOT NULL, pick_confirmation_id bigint NOT NULL, balance_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    packaging varchar(6) NOT NULL CHECK (packaging IN ('EACH','CASE','PALLET')),
    scanned_item varchar(80) NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,balance_id),
    FOREIGN KEY (tenant_id,warehouse_id,carton_id) REFERENCES packing.carton(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,pick_confirmation_id) REFERENCES picking.confirmation(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,balance_id) REFERENCES inventory.inventory_balance(tenant_id,warehouse_id,id)
);
CREATE INDEX packing_content_carton_idx ON packing.carton_content(tenant_id,warehouse_id,carton_id,id);
CREATE INDEX packing_content_pick_idx ON packing.carton_content(tenant_id,warehouse_id,pick_confirmation_id,id);
CREATE TABLE packing.reversal (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, content_id bigint NOT NULL,
    reason varchar(500) NOT NULL CHECK (btrim(reason)<>''),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,content_id),
    FOREIGN KEY (tenant_id,warehouse_id,content_id) REFERENCES packing.carton_content(tenant_id,warehouse_id,id)
);
CREATE TABLE packing.carton_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, carton_id bigint NOT NULL,
    action varchar(16) NOT NULL, status varchar(8) NOT NULL, notes varchar(500),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id,carton_id) REFERENCES packing.carton(tenant_id,warehouse_id,id)
);
CREATE TABLE packing.exception (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, carton_id bigint NOT NULL,
    code varchar(40) NOT NULL, description varchar(500) NOT NULL CHECK (btrim(description)<>''),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id,carton_id) REFERENCES packing.carton(tenant_id,warehouse_id,id)
);
CREATE TABLE packing.label_request (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, task_id bigint, carton_id bigint,
    barcode varchar(32) NOT NULL CHECK (barcode ~ '^[PC]-[0-9]+$'),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((task_id IS NULL)<>(carton_id IS NULL)),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,barcode),
    FOREIGN KEY (tenant_id,warehouse_id,task_id) REFERENCES task.work_task(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,carton_id) REFERENCES packing.carton(tenant_id,warehouse_id,id)
);
CREATE TABLE packing.label_generation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, request_id bigint NOT NULL,
    action varchar(8) NOT NULL CHECK (action IN ('GENERATE','REPRINT')),
    reason varchar(500),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (action<>'REPRINT' OR (reason IS NOT NULL AND btrim(reason)<>'')),
    FOREIGN KEY (tenant_id,warehouse_id,request_id) REFERENCES packing.label_request(tenant_id,warehouse_id,id)
);
CREATE UNIQUE INDEX initial_label_generation_idx ON packing.label_generation(tenant_id,warehouse_id,request_id) WHERE action='GENERATE';

CREATE VIEW packing.effective_content AS
SELECT content.* FROM packing.carton_content content
WHERE NOT EXISTS (SELECT 1 FROM packing.reversal r WHERE r.content_id=content.id);

CREATE FUNCTION packing.apply_content(p_tenant bigint,p_warehouse bigint,p_evidence bigint,p_reverse boolean)
RETURNS bigint LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $apply$
DECLARE evidence record;
DECLARE updated bigint;
DECLARE total numeric;
BEGIN
    IF p_reverse IS NULL THEN RAISE EXCEPTION 'Inventory correction direction required' USING ERRCODE='23514'; END IF;
    SELECT c.*,a.order_id,a.line_id,pick.destination_balance_id AS tote_balance,
           CASE WHEN p_reverse THEN rv.correlation_id ELSE c.correlation_id END AS operation_correlation
      INTO evidence
      FROM packing.carton_content c JOIN packing.carton box ON box.id=c.carton_id AND box.status='OPEN'
      JOIN packing.station_session s ON s.id=box.session_id AND s.status='OPEN'
      JOIN picking.confirmation pick ON pick.id=c.pick_confirmation_id
      JOIN wave.allocation_result a ON a.id=pick.allocation_id AND a.active AND box.order_id=a.order_id
      LEFT JOIN packing.reversal rv ON rv.content_id=c.id
     WHERE c.tenant_id=p_tenant AND c.warehouse_id=p_warehouse AND c.id=p_evidence AND (rv.id IS NOT NULL)=p_reverse;
    IF NOT FOUND OR NOT EXISTS (
        SELECT 1 FROM inventory.inventory_transaction incoming JOIN inventory.inventory_transaction outgoing
          ON outgoing.correlation_id=incoming.correlation_id AND outgoing.peer_balance_id=incoming.balance_id
            AND incoming.peer_balance_id=outgoing.balance_id AND outgoing.stock_delta=-incoming.stock_delta
          AND outgoing.reference_type=incoming.reference_type AND outgoing.reference_id=incoming.reference_id
        WHERE incoming.tenant_id=p_tenant AND incoming.warehouse_id=p_warehouse AND incoming.stock_delta=evidence.quantity
          AND incoming.balance_id=CASE WHEN p_reverse THEN evidence.tote_balance ELSE evidence.balance_id END
          AND outgoing.balance_id=CASE WHEN p_reverse THEN evidence.balance_id ELSE evidence.tote_balance END
          AND incoming.correlation_id=evidence.operation_correlation AND incoming.reference_id=evidence.carton_id
          AND incoming.reference_type=CASE WHEN p_reverse THEN 'packing_reverse' ELSE 'packing' END
          AND incoming.action='SPLIT_IN' AND outgoing.action='SPLIT_OUT'
    ) THEN RAISE EXCEPTION 'Packing requires corresponding inventory movement and open carton evidence' USING ERRCODE='23514'; END IF;
    SELECT COALESCE(sum(c.quantity),0) INTO total
      FROM packing.effective_content c JOIN picking.confirmation p ON p.id=c.pick_confirmation_id
      JOIN wave.allocation_result a ON a.id=p.allocation_id
     WHERE c.tenant_id=p_tenant AND c.warehouse_id=p_warehouse AND a.line_id=evidence.line_id;
    UPDATE outbound.order_fulfillment f SET packed_quantity=total,version=f.version+1,updated_at=clock_timestamp()
     WHERE f.tenant_id=p_tenant AND f.warehouse_id=p_warehouse AND f.line_id=evidence.line_id AND f.order_id=evidence.order_id
       AND total BETWEEN f.shipped_quantity AND f.picked_quantity
       AND f.packed_quantity=total+CASE WHEN p_reverse THEN evidence.quantity ELSE -evidence.quantity END
    RETURNING f.id INTO updated;
    IF NOT FOUND THEN RAISE EXCEPTION 'Packed quantity exceeds confirmed picking or shipment evidence' USING ERRCODE='23514'; END IF;
    RETURN updated;
END
$apply$;
REVOKE ALL ON FUNCTION packing.apply_content(bigint,bigint,bigint,boolean) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION packing.apply_content(bigint,bigint,bigint,boolean) TO warehouse_runtime;
GRANT USAGE ON SCHEMA packing TO warehouse_runtime;
GRANT SELECT,INSERT ON ALL TABLES IN SCHEMA packing TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA packing TO warehouse_runtime;
GRANT UPDATE (status,version) ON packing.station_session TO warehouse_runtime;
GRANT UPDATE (upright_only,fragile,hazard_group,version) ON packing.item_rule TO warehouse_runtime;
GRANT UPDATE (length_mm,width_mm,height_mm,tare_g,max_gross_g,max_utilization,hazmat_allowed,active,version)
ON packing.carton_type TO warehouse_runtime;
GRANT UPDATE (status,location_id,seal_code,manual_reason,measured_weight_g,measured_length_mm,measured_width_mm,measured_height_mm,version)
ON packing.carton TO warehouse_runtime;

INSERT INTO iam.permission_master (code,name,global_only) VALUES ('execution.manual_pack','Authorize packing with incomplete dimensions',false);
INSERT INTO iam.role_permission (role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE p.code='execution.manual_pack' AND r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN','WAREHOUSE_MANAGER');
