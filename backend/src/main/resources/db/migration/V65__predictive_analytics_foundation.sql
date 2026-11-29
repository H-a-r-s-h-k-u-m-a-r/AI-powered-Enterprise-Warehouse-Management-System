CREATE SCHEMA prediction;
REVOKE ALL ON SCHEMA prediction FROM PUBLIC;
GRANT USAGE ON SCHEMA prediction TO warehouse_runtime;

CREATE TABLE prediction.dataset (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    revision smallint NOT NULL DEFAULT 1 CHECK (revision=1),
    origin varchar(16) NOT NULL CHECK (origin IN ('OPERATIONAL','SYNTHETIC')),
    series varchar(20) NOT NULL CHECK (series IN ('ITEM_DEMAND','ORDER_VOLUME','OPERATIONS')),
    item_id bigint,
    seed integer CHECK (seed>=0),
    first_date date NOT NULL, last_date date NOT NULL CHECK (last_date-first_date BETWEEN 0 AND 365),
    time_zone varchar(64) NOT NULL, policy_revision integer NOT NULL CHECK (policy_revision>=0),
    observed_at timestamptz NOT NULL, feature_revision smallint NOT NULL CHECK (feature_revision>0),
    fingerprint char(64) NOT NULL CHECK (fingerprint ~ '^[a-f0-9]{64}$'),
    provenance jsonb NOT NULL CHECK (jsonb_typeof(provenance)='object' AND pg_column_size(provenance)<=8192),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id), correlation_id uuid NOT NULL,
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES workbench.warehouse_scope(tenant_id,warehouse_id),
    FOREIGN KEY (tenant_id,item_id) REFERENCES master.item_master(tenant_id,id),
    CHECK ((origin='SYNTHETIC')=(seed IS NOT NULL)),
    CHECK (CASE WHEN origin='OPERATIONAL' AND series='ITEM_DEMAND' THEN item_id IS NOT NULL ELSE item_id IS NULL END)
);
CREATE INDEX prediction_dataset_scope_idx ON prediction.dataset(tenant_id,warehouse_id,id DESC);

CREATE TABLE prediction.feature_snapshot (
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, dataset_id bigint NOT NULL,
    business_date date NOT NULL,
    features jsonb NOT NULL CHECK (jsonb_typeof(features)='object' AND pg_column_size(features)<=4096),
    PRIMARY KEY (tenant_id,warehouse_id,dataset_id,business_date),
    FOREIGN KEY (tenant_id,warehouse_id,dataset_id) REFERENCES prediction.dataset(tenant_id,warehouse_id,id)
);

CREATE TABLE prediction.model_registry (
    code varchar(40) PRIMARY KEY, family varchar(24) NOT NULL, description varchar(160) NOT NULL
);
INSERT INTO prediction.model_registry VALUES
  ('NAIVE','DEMAND','Most recent observed value'),
  ('SEASONAL_NAIVE','DEMAND','Same position in the preceding season'),
  ('SEASONAL_MEAN','DEMAND','Mean of recent observed values at the same seasonal position'),
  ('INVENTORY_COVERAGE','INVENTORY','Deterministic inventory coverage and aging'),
  ('WAVE_CAPACITY','WAVE','Deterministic workload and capacity estimate'),
  ('WAVE_RIDGE','WAVE','Regularized linear regression on chronological wave observations'),
  ('PICK_LOAD_BALANCE','LABOR','Deterministic bounded eligible task assignment');

CREATE TABLE prediction.model_version (
    code varchar(40) NOT NULL REFERENCES prediction.model_registry(code),
    revision smallint NOT NULL CHECK (revision>0), feature_revision smallint NOT NULL CHECK (feature_revision>0),
    PRIMARY KEY (code,revision)
);
INSERT INTO prediction.model_version(code,revision,feature_revision) SELECT code,1,1 FROM prediction.model_registry;

CREATE TABLE prediction.training_run (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, dataset_id bigint NOT NULL,
    model varchar(40), model_revision smallint,
    status varchar(24) NOT NULL CHECK (status IN ('READY','INSUFFICIENT_DATA','ENGINE_UNAVAILABLE')),
    request jsonb NOT NULL CHECK (jsonb_typeof(request)='object' AND pg_column_size(request)<=8192),
    summary jsonb NOT NULL CHECK (jsonb_typeof(summary)='object' AND pg_column_size(summary)<=8192),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id), correlation_id uuid NOT NULL,
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,dataset_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,dataset_id) REFERENCES prediction.dataset(tenant_id,warehouse_id,id),
    FOREIGN KEY (model,model_revision) REFERENCES prediction.model_version(code,revision) MATCH FULL,
    CHECK ((status='READY')=(model IS NOT NULL))
);
CREATE INDEX prediction_run_scope_idx ON prediction.training_run(tenant_id,warehouse_id,dataset_id,id DESC);

CREATE TABLE prediction.evaluation_result (
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, run_id bigint NOT NULL,
    model varchar(40) NOT NULL, model_revision smallint NOT NULL,
    partition varchar(12) NOT NULL CHECK (partition IN ('VALIDATION','TEST')),
    observations smallint NOT NULL CHECK (observations>0), mae numeric NOT NULL CHECK (mae>=0),
    rmse numeric NOT NULL CHECK (rmse>=0), wape numeric CHECK (wape>=0),
    PRIMARY KEY (tenant_id,warehouse_id,run_id,model,partition),
    FOREIGN KEY (model,model_revision) REFERENCES prediction.model_version(code,revision),
    FOREIGN KEY (tenant_id,warehouse_id,run_id) REFERENCES prediction.training_run(tenant_id,warehouse_id,id)
);

CREATE TABLE prediction.prediction (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    run_id bigint, metric varchar(30) NOT NULL CHECK (metric IN ('DAILY_FORECAST','INVENTORY_RISK','WAVE_ESTIMATE')),
    item_id bigint, wave_id bigint,
    model varchar(40) NOT NULL, model_revision smallint NOT NULL,
    as_of timestamptz NOT NULL,
    evidence jsonb NOT NULL CHECK (jsonb_typeof(evidence)='object' AND pg_column_size(evidence)<=16384),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id), correlation_id uuid NOT NULL,
    UNIQUE (tenant_id,warehouse_id,id), UNIQUE (tenant_id,warehouse_id,run_id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES workbench.warehouse_scope(tenant_id,warehouse_id),
    FOREIGN KEY (tenant_id,warehouse_id,run_id) REFERENCES prediction.training_run(tenant_id,warehouse_id,id),
    FOREIGN KEY (model,model_revision) REFERENCES prediction.model_version(code,revision),
    FOREIGN KEY (tenant_id,item_id) REFERENCES master.item_master(tenant_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id) REFERENCES wave.wave_header(tenant_id,warehouse_id,id),
    CHECK (CASE metric WHEN 'DAILY_FORECAST' THEN run_id IS NOT NULL AND wave_id IS NULL
          WHEN 'INVENTORY_RISK' THEN item_id IS NOT NULL AND wave_id IS NULL
          WHEN 'WAVE_ESTIMATE' THEN wave_id IS NOT NULL AND item_id IS NULL END)
);
CREATE INDEX prediction_results_scope_idx ON prediction.prediction(tenant_id,warehouse_id,metric,id DESC);

CREATE TABLE prediction.forecast (
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, prediction_id bigint NOT NULL,
    business_date date NOT NULL, expected numeric NOT NULL CHECK (expected>=0),
    lower_bound numeric, upper_bound numeric,
    PRIMARY KEY (tenant_id,warehouse_id,prediction_id,business_date),
    FOREIGN KEY (tenant_id,warehouse_id,prediction_id) REFERENCES prediction.prediction(tenant_id,warehouse_id,id),
    CHECK ((lower_bound IS NULL AND upper_bound IS NULL) OR
        (lower_bound IS NOT NULL AND upper_bound IS NOT NULL AND lower_bound>=0 AND lower_bound<=expected AND upper_bound>=expected))
);

CREATE TABLE prediction.optimization_scenario (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL,
    wave_id bigint NOT NULL, observed_at timestamptz NOT NULL,
    parameters jsonb NOT NULL CHECK (jsonb_typeof(parameters)='object' AND pg_column_size(parameters)<=32768),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id), correlation_id uuid NOT NULL,
    UNIQUE (tenant_id,warehouse_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,wave_id) REFERENCES wave.wave_header(tenant_id,warehouse_id,id)
);

CREATE TABLE prediction.optimization_result (
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, scenario_id bigint NOT NULL,
    model varchar(40) NOT NULL, model_revision smallint NOT NULL,
    result jsonb NOT NULL CHECK (jsonb_typeof(result)='object' AND pg_column_size(result)<=65536),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id,warehouse_id,scenario_id),
    FOREIGN KEY (tenant_id,warehouse_id,scenario_id) REFERENCES prediction.optimization_scenario(tenant_id,warehouse_id,id),
    FOREIGN KEY (model,model_revision) REFERENCES prediction.model_version(code,revision)
);

CREATE TABLE prediction.feedback (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL, warehouse_id bigint NOT NULL, prediction_id bigint NOT NULL,
    rating varchar(16) NOT NULL CHECK (rating IN ('USEFUL','INACCURATE','UNVERIFIED')),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id), correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id,prediction_id) REFERENCES prediction.prediction(tenant_id,warehouse_id,id)
);
CREATE INDEX prediction_feedback_scope_idx ON prediction.feedback(tenant_id,warehouse_id,prediction_id);

CREATE VIEW prediction.model_monitor AS
SELECT tenant_id,warehouse_id,model,model_revision,status,count(*) AS runs,max(created_at) AS latest_run
FROM prediction.training_run GROUP BY tenant_id,warehouse_id,model,model_revision,status;

INSERT INTO iam.permission_master(code,name,global_only) VALUES
    ('prediction.read','View scoped predictive analytics',false),
    ('prediction.dataset','Create scoped predictive datasets',false),
    ('prediction.run','Evaluate bounded predictive models and scenarios',false),
    ('prediction.feedback','Record feedback on scoped predictions',false);
INSERT INTO iam.role_permission(role_id,permission_id)
SELECT r.id,p.id FROM iam.role_master r CROSS JOIN iam.permission_master p
WHERE p.code LIKE 'prediction.%' AND r.code IN ('PLATFORM_ADMIN','TENANT_ADMIN','WAREHOUSE_MANAGER')
ON CONFLICT DO NOTHING;

GRANT SELECT ON ALL TABLES IN SCHEMA prediction TO warehouse_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA prediction TO warehouse_runtime;
GRANT INSERT ON prediction.dataset,prediction.feature_snapshot,prediction.training_run,prediction.evaluation_result,
    prediction.prediction,prediction.forecast,prediction.optimization_scenario,prediction.optimization_result,
    prediction.feedback TO warehouse_runtime;
