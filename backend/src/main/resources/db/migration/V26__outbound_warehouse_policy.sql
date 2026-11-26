CREATE TABLE config.outbound_policy (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    revision bigint NOT NULL CHECK (revision>0),
    time_zone varchar(64) NOT NULL CHECK (btrim(time_zone)<>''),
    planning_days int NOT NULL CHECK (planning_days BETWEEN 0 AND 365),
    require_route boolean NOT NULL,
    max_priority_rank int NOT NULL CHECK (max_priority_rank BETWEEN 1 AND 99),
    late_ship_action varchar(5) NOT NULL CHECK (late_ship_action IN ('BLOCK','WARN')),
    allow_partial boolean NOT NULL,
    shortage_action varchar(9) NOT NULL CHECK (shortage_action IN ('BLOCK','PARTIAL','BACKORDER')),
    allow_split boolean NOT NULL,
    cancellation_days_before_ship int CHECK (cancellation_days_before_ship BETWEEN 0 AND 365),
    allow_backorder boolean NOT NULL,
    age_warning_days int NOT NULL CHECK (age_warning_days BETWEEN 1 AND 3650),
    event_codes varchar(1530) NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,revision),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES config.operating_warehouse(tenant_id,warehouse_id),
    CHECK (shortage_action<>'PARTIAL' OR allow_partial),
    CHECK (shortage_action<>'BACKORDER' OR allow_backorder)
);

CREATE VIEW config.outbound_policy_effective AS
SELECT w.tenant_id,w.warehouse_id,COALESCE(p.revision,0) AS revision,COALESCE(p.time_zone,'UTC') AS time_zone,
       COALESCE(p.planning_days,7) AS planning_days,COALESCE(p.require_route,false) AS require_route,
       COALESCE(p.max_priority_rank,99) AS max_priority_rank,COALESCE(p.late_ship_action,'BLOCK') AS late_ship_action,
       COALESCE(p.allow_partial,false) AS allow_partial,COALESCE(p.shortage_action,'BLOCK') AS shortage_action,
       COALESCE(p.allow_split,true) AS allow_split,p.cancellation_days_before_ship,
       COALESCE(p.allow_backorder,true) AS allow_backorder,COALESCE(p.age_warning_days,7) AS age_warning_days,
       COALESCE(p.event_codes,'') AS event_codes
  FROM config.operating_warehouse w LEFT JOIN LATERAL (
       SELECT * FROM config.outbound_policy p WHERE p.tenant_id=w.tenant_id AND p.warehouse_id=w.warehouse_id
       ORDER BY revision DESC LIMIT 1) p ON true;

GRANT SELECT, INSERT ON config.outbound_policy TO warehouse_runtime;
GRANT USAGE ON SEQUENCE config.outbound_policy_id_seq TO warehouse_runtime;
GRANT SELECT ON config.outbound_policy_effective TO warehouse_runtime;
