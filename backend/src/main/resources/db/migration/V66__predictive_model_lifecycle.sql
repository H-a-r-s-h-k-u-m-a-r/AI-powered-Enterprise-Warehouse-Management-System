INSERT INTO prediction.model_registry VALUES
 ('SHIPMENT_CAPACITY','SHIPPING','Deterministic shipment deadline and remaining workload estimate'),
 ('ROLLING_MEDIAN','SYSTEM','Rolling median and median absolute deviation threshold');
INSERT INTO prediction.model_version(code,revision,feature_revision) VALUES ('SHIPMENT_CAPACITY',1,1),('ROLLING_MEDIAN',1,1);

ALTER TABLE prediction.training_run ADD COLUMN latency_ms integer NOT NULL DEFAULT 0 CHECK (latency_ms BETWEEN 0 AND 60000);
ALTER TABLE prediction.prediction ADD COLUMN shipment_id bigint;
ALTER TABLE prediction.prediction DROP CONSTRAINT prediction_metric_check;
ALTER TABLE prediction.prediction ADD CONSTRAINT prediction_metric_types CHECK (metric IN
    ('DAILY_FORECAST','INVENTORY_RISK','WAVE_ESTIMATE','SHIPMENT_RISK','SYSTEM_ANOMALIES'));
ALTER TABLE prediction.prediction ADD CONSTRAINT prediction_shipment_scope
    FOREIGN KEY (tenant_id,warehouse_id,shipment_id) REFERENCES shipping.shipment(tenant_id,warehouse_id,id);
ALTER TABLE prediction.prediction ADD CONSTRAINT prediction_shipment_check
    CHECK ((metric='SHIPMENT_RISK')=(shipment_id IS NOT NULL));

CREATE TABLE prediction.model_candidate (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, run_id bigint NOT NULL,
    family varchar(24) NOT NULL CHECK (family='WAVE'), artifact jsonb NOT NULL CHECK (jsonb_typeof(artifact)='object' AND pg_column_size(artifact)<=4096),
    checksum char(64) NOT NULL CHECK (checksum ~ '^[a-f0-9]{64}$'),
    validation_supported boolean NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,run_id),
    FOREIGN KEY (tenant_id,warehouse_id,run_id) REFERENCES prediction.training_run(tenant_id,warehouse_id,id)
);
CREATE TABLE prediction.model_state (
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, candidate_id bigint NOT NULL,
    revision integer NOT NULL CHECK (revision>=1),
    state varchar(12) NOT NULL CHECK (state IN ('CANDIDATE','VALIDATED','APPROVED','ACTIVE','RETIRED')),
    reason varchar(280) NOT NULL CHECK (btrim(reason)<>''),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id), correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id,warehouse_id,candidate_id,revision),
    FOREIGN KEY (tenant_id,warehouse_id,candidate_id) REFERENCES prediction.model_candidate(tenant_id,warehouse_id,id)
);
CREATE VIEW prediction.current_model AS
SELECT c.tenant_id,c.warehouse_id,c.id,c.run_id,c.family,c.checksum,c.validation_supported,c.created_at,
       s.revision,s.state,s.actor_id,s.created_at AS state_at
FROM prediction.model_candidate c JOIN LATERAL (
    SELECT revision,state,actor_id,created_at FROM prediction.model_state s
    WHERE (s.tenant_id,s.warehouse_id,s.candidate_id)=(c.tenant_id,c.warehouse_id,c.id) ORDER BY revision DESC LIMIT 1
) s ON true;

ALTER TABLE prediction.prediction ADD COLUMN candidate_id bigint;
ALTER TABLE prediction.prediction ADD CONSTRAINT prediction_served_model_scope
    FOREIGN KEY (tenant_id,warehouse_id,candidate_id) REFERENCES prediction.model_candidate(tenant_id,warehouse_id,id);
ALTER TABLE prediction.feedback ADD COLUMN business_date date;
ALTER TABLE prediction.feedback ADD COLUMN actual numeric CHECK (actual>=0 AND actual<=1000000000000);
ALTER TABLE prediction.feedback ADD COLUMN expected numeric CHECK (expected>=0);
ALTER TABLE prediction.feedback ADD CONSTRAINT prediction_actual_triplet
    CHECK ((business_date IS NULL AND actual IS NULL AND expected IS NULL) OR (actual IS NOT NULL AND expected IS NOT NULL));
CREATE UNIQUE INDEX prediction_feedback_actual_once
    ON prediction.feedback (tenant_id,warehouse_id,prediction_id,coalesce(business_date,DATE '0001-01-01')) WHERE actual IS NOT NULL;

CREATE TABLE prediction.serving_observation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    operation varchar(24) NOT NULL CHECK (operation IN ('INVENTORY','WAVE','SHIPMENT','MONITOR','LABOR')),
    outcome varchar(24) NOT NULL CHECK (outcome IN ('READY','FALLBACK','ENGINE_UNAVAILABLE','INSUFFICIENT_DATA','OBSERVED','FEASIBLE','INFEASIBLE','PARTIAL')),
    prediction_id bigint,
    latency_ms integer NOT NULL CHECK (latency_ms BETWEEN 0 AND 60000),
    feature_values jsonb NOT NULL CHECK (jsonb_typeof(feature_values)='object' AND pg_column_size(feature_values)<=2048),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id), correlation_id uuid NOT NULL,
    observed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES workbench.warehouse_scope(tenant_id,warehouse_id),
    FOREIGN KEY (tenant_id,warehouse_id,prediction_id) REFERENCES prediction.prediction(tenant_id,warehouse_id,id)
);
CREATE INDEX prediction_serving_scope_idx ON prediction.serving_observation(tenant_id,warehouse_id,id DESC);

CREATE TABLE prediction.incident_evidence (
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, prediction_id bigint NOT NULL, incident_id bigint NOT NULL,
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id), correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id,warehouse_id,incident_id),
    FOREIGN KEY (tenant_id,warehouse_id,prediction_id) REFERENCES prediction.prediction(tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,incident_id) REFERENCES support.incident(tenant_id,warehouse_id,id)
);

INSERT INTO iam.permission_master(code,name,global_only) VALUES ('prediction.model.manage','Review and activate scoped prediction models',false);
INSERT INTO iam.role_permission(role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE p.code='prediction.model.manage' AND r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN')
ON CONFLICT DO NOTHING;

GRANT SELECT ON prediction.model_candidate,prediction.model_state,prediction.current_model,prediction.serving_observation,
    prediction.incident_evidence TO warehouse_runtime;
GRANT INSERT ON prediction.model_candidate,prediction.model_state,prediction.serving_observation,prediction.incident_evidence TO warehouse_runtime;
GRANT USAGE ON SEQUENCE prediction.model_candidate_id_seq,prediction.serving_observation_id_seq TO warehouse_runtime;
