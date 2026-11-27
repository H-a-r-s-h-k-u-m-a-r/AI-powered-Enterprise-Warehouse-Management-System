CREATE TABLE packing.staging_assignment (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, carton_id bigint NOT NULL,
    source_location_id bigint NOT NULL, destination_location_id bigint NOT NULL,
    carton_version bigint NOT NULL, quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    status varchar(10) NOT NULL DEFAULT 'ASSIGNED' CHECK (status IN ('ASSIGNED','CONFIRMED','CANCELLED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version>=0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id),
    CHECK (source_location_id<>destination_location_id),
    FOREIGN KEY (tenant_id,warehouse_id,carton_id) REFERENCES packing.carton(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,source_location_id) REFERENCES task.execution_location(tenant_id,warehouse_id,location_id),
    FOREIGN KEY (tenant_id,warehouse_id,destination_location_id) REFERENCES task.execution_location(tenant_id,warehouse_id,location_id)
);
CREATE UNIQUE INDEX one_staging_assignment_idx ON packing.staging_assignment(tenant_id,warehouse_id,carton_id)
WHERE status IN ('ASSIGNED','CONFIRMED');
CREATE INDEX staging_capacity_idx ON packing.staging_assignment(tenant_id,warehouse_id,destination_location_id) WHERE status='ASSIGNED';
CREATE TABLE packing.staging_confirmation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, assignment_id bigint NOT NULL,
    quantity numeric(24,6) NOT NULL CHECK (quantity>0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,assignment_id),
    FOREIGN KEY (tenant_id,warehouse_id,assignment_id) REFERENCES packing.staging_assignment(tenant_id,warehouse_id,id)
);
GRANT SELECT,INSERT ON packing.staging_assignment,packing.staging_confirmation TO warehouse_runtime;
GRANT UPDATE (status,version) ON packing.staging_assignment TO warehouse_runtime;
GRANT USAGE ON SEQUENCE packing.staging_assignment_id_seq,packing.staging_confirmation_id_seq TO warehouse_runtime;

CREATE VIEW wave.execution_progress AS
WITH allocations AS (
    SELECT wave_id,COALESCE(sum(committed_quantity) FILTER (WHERE active),0) AS allocated_quantity
    FROM picking.effective_allocation GROUP BY wave_id
), picks AS (
    SELECT wave_id,sum(quantity) AS picked_quantity,max(created_at) AS observed_at
    FROM picking.confirmation GROUP BY wave_id
), boxes AS (
    SELECT p.wave_id,sum(c.quantity) AS packed_quantity,
           COALESCE(sum(c.quantity) FILTER (WHERE b.status='STAGED'),0) AS staged_quantity,
           count(DISTINCT b.id) FILTER (WHERE b.status='OPEN') AS open_cartons,max(c.created_at) AS observed_at
    FROM packing.effective_content c JOIN picking.confirmation p ON p.id=c.pick_confirmation_id
    JOIN packing.carton b ON b.id=c.carton_id GROUP BY p.wave_id
), work AS (
    SELECT p.wave_id,count(*) FILTER (WHERE t.status='IN_PROGRESS') AS started_tasks,
           count(*) FILTER (WHERE t.status='BLOCKED') AS blocked_tasks,
           count(*) FILTER (WHERE t.status='EXCEPTION') AS task_exceptions
    FROM wave.pick_detail p JOIN task.work_task t ON t.id=p.task_id GROUP BY p.wave_id
), open_sessions AS (
    SELECT c.wave_id,count(DISTINCT s.id) AS active_sessions
    FROM packing.station_session s JOIN wave.order_commitment c ON c.order_id=s.order_id AND c.active
    WHERE s.status='OPEN' GROUP BY c.wave_id
), facts AS (
    SELECT w.id,w.tenant_id,w.warehouse_id,w.code,w.status AS wave_status,w.version,w.correlation_id,
        COALESCE(allocations.allocated_quantity,0) AS allocated_quantity,COALESCE(picks.picked_quantity,0) AS picked_quantity,
        COALESCE(boxes.packed_quantity,0) AS packed_quantity,COALESCE(boxes.staged_quantity,0) AS staged_quantity,
        COALESCE(work.blocked_tasks,0) AS blocked_tasks,COALESCE(work.started_tasks,0) AS started_tasks,
        COALESCE(work.task_exceptions,0) AS task_exceptions,COALESCE(boxes.open_cartons,0) AS open_cartons,
        COALESCE(open_sessions.active_sessions,0) AS active_sessions,
        greatest(w.updated_at,picks.observed_at,boxes.observed_at) AS observed_at
    FROM wave.wave_header w LEFT JOIN allocations ON allocations.wave_id=w.id LEFT JOIN picks ON picks.wave_id=w.id
    LEFT JOIN boxes ON boxes.wave_id=w.id LEFT JOIN work ON work.wave_id=w.id LEFT JOIN open_sessions ON open_sessions.wave_id=w.id
)
SELECT facts.*,CASE WHEN wave_status<>'RELEASED' THEN wave_status::text
       WHEN task_exceptions>0 THEN 'EXECUTION_EXCEPTION'
       WHEN allocated_quantity>0 AND staged_quantity=allocated_quantity THEN 'READY_FOR_SHIPMENT'
       WHEN allocated_quantity>0 AND packed_quantity=allocated_quantity AND open_cartons=0 THEN 'PACKING_COMPLETED'
       WHEN packed_quantity>0 OR active_sessions>0 THEN 'PACKING_IN_PROGRESS'
       WHEN allocated_quantity>0 AND picked_quantity=allocated_quantity THEN 'PICKING_COMPLETED'
       WHEN picked_quantity>0 THEN 'PARTIALLY_PICKED'
       WHEN started_tasks>0 THEN 'PICKING_IN_PROGRESS' ELSE 'RELEASED' END AS status
FROM facts;
GRANT SELECT ON wave.execution_progress TO warehouse_runtime;
