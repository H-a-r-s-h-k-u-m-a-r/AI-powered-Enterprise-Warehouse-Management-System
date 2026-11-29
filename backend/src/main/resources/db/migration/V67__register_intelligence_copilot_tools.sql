INSERT INTO ai.tool_definition(code,description,permission_code,risk,timeout_ms,policy,audit_required) VALUES
    ('DEMAND_FORECASTS','Read scoped demand forecasts','prediction.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('INVENTORY_RISKS','Read scoped inventory coverage risk','prediction.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('WAVE_ESTIMATES','Read scoped wave completion estimates','prediction.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('SHIPMENT_RISKS','Read scoped shipment delay risk','prediction.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('OPERATIONAL_ANOMALIES','Read scoped anomaly observations','prediction.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('OPTIMIZATION_SCENARIOS','Read scoped review-only optimization comparisons','prediction.read','READ_ONLY',2500,'SIGNED_USER_READ',true),
    ('MODEL_LIMITATIONS','Read model interpretation and governance limits','prediction.read','READ_ONLY',2500,'SIGNED_USER_READ',true);
