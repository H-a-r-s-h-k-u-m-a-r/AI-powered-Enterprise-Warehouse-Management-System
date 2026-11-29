package com.warehouseos.prediction;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.warehouseos.copilot.PredictionGateway;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import com.warehouseos.support.PredictionIncidentBridge;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.prediction.PredictionDataset.SCOPE;

@Service
@Profile("local")
class PredictiveEvidence {
    static final List<String> LIMITATIONS=List.of("REVIEW_ONLY","SYNTHETIC_DATA","ASSUMED_CAPACITY","ONE_DAY_INTERVAL","MISSING_INPUTS");
    private final OpsDatabase db;
    private final PredictionDataset datasets;
    private final PredictiveResults results;
    private final PredictionGateway engine;
    private final PredictionIncidentBridge incidents;
    private final org.springframework.transaction.PlatformTransactionManager transactions;

    PredictiveEvidence(OpsDatabase db,PredictionDataset datasets,PredictiveResults results,PredictionGateway engine,PredictionIncidentBridge incidents,
                       org.springframework.transaction.PlatformTransactionManager transactions) {
        this.db=db;this.datasets=datasets;this.results=results;this.engine=engine;this.incidents=incidents;this.transactions=transactions;
    }

    Map<String,Object> limits() {
        return v("items",LIMITATIONS.stream().map(code->v("code",code,"description",limitation(code))).toList());
    }

    Map<String,Object> explain(Scope scope,long id) {
        var data=results.details(scope,id);
        var evidence=(JsonNode)data.get("evidence");
        var metric=(String)data.get("metric");
        var fact=evidence.path("result");
        var basis=new ArrayList<String>();
        if ("SYNTHETIC".equals(evidence.path("origin").asString())) basis.add("SYNTHETIC_DATA");
        if ("ONE_DAY_INTERVAL".equals(fact.path("interval").asString()) || "EMPIRICAL_90_ONE_DAY".equals(fact.path("interval").asString())) {
            basis.add("ONE_DAY_INTERVAL");
        }
        if (List.of("WAVE_ESTIMATE","SHIPMENT_RISK").contains(metric)) basis.add("ASSUMED_CAPACITY");
        if ("INSUFFICIENT_DATA".equals(fact.path("status").asString())) basis.add("MISSING_INPUTS");
        basis.add("REVIEW_ONLY");
        var reply=engine.run(scope,PredictionGateway.Operation.EXPLAIN,v("metric",metric,"caveats",basis));
        String model=reply.body()==null?"":reply.body().path("model").asString("");
        var value=reply.body()==null?null:reply.body().path("draft").path("primary_caveat").asString("");
        boolean trusted=value!=null && basis.contains(value) && model.matches("gemini-[a-z0-9][a-z0-9.-]{0,72}")
                && reply.body().path("draft").size()==1 && reply.body().size()==2;
        String code=trusted?value:basis.getFirst();
        var actual=trusted?"GEMINI":"LOCAL";
        var message=v("predictionId",data.get("id"),"metric",metric,"provider",actual,"model",trusted?model:null,
                "latencyMs",reply.latencyMs(),"status",trusted?"GROUNDED":reply.error()==null?"PROVIDER_INVALID_OUTPUT":reply.error(),
                "primaryCaveat",code,"description",limitation(code),"evidence",evidence,"points",data.get("points"));
        recordExplanation(scope,id,actual,code,reply.latencyMs());
        return message;
    }

    private void recordExplanation(Scope scope,long id,String provider,String code,int latency) {
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(
                status->db.audit("EXPLAIN_PREDICTION","prediction",scope,null,v("id",id,"provider",provider,"caveat",code,"latency_ms",latency)));
    }

    @Transactional(timeout=8)
    public Map<String,Object> incident(Scope scope,long id) {
        var prediction=results.load(scope,id);
        var metric=PredictiveResults.Metric.valueOf((String)prediction.get("metric"));
        String category=switch(metric) {
            case DAILY_FORECAST -> "OUTBOUND";
            case INVENTORY_RISK -> "INVENTORY";
            case WAVE_ESTIMATE -> "WAVE";
            case SHIPMENT_RISK -> "SHIPPING";
            case SYSTEM_ANOMALIES -> "APPLICATION";
        };
        boolean synthetic="SYNTHETIC".equals(((JsonNode)prediction.get("evidence")).path("origin").asString());
        var incident=incidents.create(scope,category,id,(String)prediction.get("model"),synthetic);
        long incidentId=Long.parseLong(incident.get("id").toString());
        db.insert("prediction.incident_evidence",scope,v("prediction_id",id,"incident_id",incidentId,
                "actor_id",db.actor(),"correlation_id",db.correlation()));
        db.audit("LINK_INCIDENT","prediction",scope,null,v("id",id,"incidentId",incidentId));
        return v("id",Long.toString(incidentId),"status",incident.get("status"),"predictionId",Long.toString(id));
    }

    Map<String,Object> monitoring(Scope scope) {
        var allowed=new ArrayList<String>();
        if (all(scope,List.of("wave.read","execution.read","inventory.read","outbound.read"))) {
            allowed.add("WAVE"); allowed.add("LABOR");
        }
        if (all(scope,List.of("shipping.read","execution.read","outbound.read","wave.read"))) allowed.add("SHIPMENT");
        if (all(scope,List.of("inventory.read","inbound.read","wave.read"))) allowed.add("INVENTORY");
        if (all(scope,List.of("console.read","integration.read"))) allowed.add("MONITOR");
        var usage=allowed.isEmpty()?List.<Map<String,Object>>of():db.rows("""
                SELECT operation,count(*) AS observations,
                       count(*) FILTER(WHERE outcome IN ('ENGINE_UNAVAILABLE','FALLBACK')) AS engine_limitations,
                       round(avg(latency_ms),1) AS mean_latency_ms,
                       count(*) FILTER (WHERE outcome='INSUFFICIENT_DATA') AS insufficient,
                       sum(missing_features) AS missing_features,sum(total_features) AS total_features
                FROM (
                  SELECT operation,outcome,latency_ms,
                     (SELECT count(*) FROM jsonb_each(feature_values) WHERE value='null'::jsonb) AS missing_features,
                     (SELECT count(*) FROM jsonb_each(feature_values)) AS total_features
                  FROM prediction.serving_observation
                  WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND operation IN (:allowed)
                    AND observed_at>=statement_timestamp()-interval '30 days'
                ) sample GROUP BY operation ORDER BY operation
                """,scope,v("allowed",allowed)).stream().map(OpsDatabase::present).toList();
        var errors=db.rows("""
                SELECT p.model,p.metric,COALESCE(d.series,'DURATION_MINUTES') AS series,p.evidence->>'origin' AS origin,
                       count(*) AS reported_actuals,round(avg(abs(f.actual-f.expected)),3) AS mae,
                       round(sqrt(avg(power(f.actual-f.expected,2))),3) AS rmse,
                       round(sum(abs(f.actual-f.expected))/NULLIF(sum(f.actual),0),6) AS wape,
                       round(avg(b.mae),3) AS heldout_mae,
                       CASE WHEN count(b.mae)<20 OR p.evidence->>'origin'<>'OPERATIONAL' THEN 'INSUFFICIENT_DATA'
                         WHEN avg(abs(f.actual-f.expected))>avg(b.mae)*1.25 THEN 'REVIEW_POSSIBLE_DEGRADATION'
                         ELSE 'WITHIN_HELDOUT_COMPARISON' END AS status
                FROM prediction.feedback f JOIN prediction.prediction p
                 ON (p.tenant_id,p.warehouse_id,p.id)=(f.tenant_id,f.warehouse_id,f.prediction_id)
                LEFT JOIN prediction.model_candidate m
                  ON (m.tenant_id,m.warehouse_id,m.id)=(p.tenant_id,p.warehouse_id,p.candidate_id)
                LEFT JOIN prediction.training_run r
                  ON (r.tenant_id,r.warehouse_id,r.id)=(p.tenant_id,p.warehouse_id,coalesce(p.run_id,m.run_id))
                LEFT JOIN prediction.dataset d ON (d.tenant_id,d.warehouse_id,d.id)=(r.tenant_id,r.warehouse_id,r.dataset_id)
                LEFT JOIN prediction.evaluation_result b
                  ON (b.tenant_id,b.warehouse_id,b.run_id,b.model,b.partition)=(r.tenant_id,r.warehouse_id,r.id,p.model,'TEST')
                WHERE f.tenant_id=:tenant_id AND f.warehouse_id=:warehouse_id AND f.actual IS NOT NULL
                  AND f.created_at>=statement_timestamp()-interval '30 days'
                  AND (p.metric='DAILY_FORECAST' AND (p.evidence->>'origin'='SYNTHETIC' OR :demand)
                    OR p.metric='WAVE_ESTIMATE' AND :wave OR p.metric='SHIPMENT_RISK' AND :shipping)
                GROUP BY p.model,p.metric,d.series,p.evidence->>'origin' ORDER BY p.model,p.metric,d.series
                """,scope,v("demand",db.can(scope,"outbound.read"),"wave",allowed.contains("WAVE"),"shipping",allowed.contains("SHIPMENT")))
                .stream().map(OpsDatabase::present).toList();

        var distribution=allowed.contains("WAVE")?distribution(scope):List.of();
        return v("usage",usage,"reportedOutcomeErrors",errors,"waveFeatureChange",distribution,
                "recommendation","Review feedback and feature distributions before considering retraining.");
    }

    private boolean all(Scope scope,List<String> permissions) {
        return permissions.stream().allMatch(permission->db.can(scope,permission));
    }

    private List<Map<String,Object>> distribution(Scope scope) {
        var windows=db.rows("""
                WITH sampled AS (
                  SELECT p.candidate_id,
                         (o.observed_at>statement_timestamp()-interval '14 days') AS recent,
                         CAST(o.feature_values->>'units' AS numeric) AS units,
                         CAST(o.feature_values->>'tasks' AS numeric) AS tasks
                  FROM prediction.serving_observation o JOIN prediction.prediction p
                    ON (p.tenant_id,p.warehouse_id,p.id)=(o.tenant_id,o.warehouse_id,o.prediction_id)
                  WHERE o.tenant_id=:tenant_id AND o.warehouse_id=:warehouse_id AND o.operation='WAVE'
                    AND p.candidate_id IS NOT NULL AND o.observed_at>statement_timestamp()-interval '28 days'
                )
                SELECT candidate_id,count(*) FILTER(WHERE recent) AS recent_count,count(*) FILTER(WHERE NOT recent) AS prior_count,
                       round(avg(units) FILTER(WHERE recent),2) AS recent_units,round(avg(units) FILTER(WHERE NOT recent),2) AS prior_units,
                       round(avg(tasks) FILTER(WHERE recent),2) AS recent_tasks,round(avg(tasks) FILTER(WHERE NOT recent),2) AS prior_tasks,
                       CASE WHEN count(*) FILTER(WHERE recent)<20 OR count(*) FILTER(WHERE NOT recent)<20 THEN 'INSUFFICIENT_DATA'
                         WHEN abs(avg(units) FILTER(WHERE recent)-avg(units) FILTER(WHERE NOT recent))
                               > greatest(1,avg(units) FILTER(WHERE NOT recent))*.25
                           OR abs(avg(tasks) FILTER(WHERE recent)-avg(tasks) FILTER(WHERE NOT recent))
                               > greatest(1,avg(tasks) FILTER(WHERE NOT recent))*.25
                         THEN 'REVIEW_FEATURE_SHIFT' ELSE 'WITHIN_MEAN_COMPARISON' END AS status
                FROM sampled GROUP BY candidate_id ORDER BY candidate_id DESC LIMIT 20
                """,scope,Map.of());
        return windows.stream().map(OpsDatabase::present).toList();
    }

    private static String limitation(String code) {
        return switch(code) {
            case "SYNTHETIC_DATA" -> "Synthetic evaluation checks behavior in development. Real warehouse effectiveness requires separate evidence.";
            case "ASSUMED_CAPACITY" -> "Capacity comes from scenario assumptions and the current authorized workload.";
            case "ONE_DAY_INTERVAL" -> "The empirical interval applies to the first forecast day.";
            case "MISSING_INPUTS" -> "Some required observations were unavailable.";
            default -> "Review this result alongside current warehouse facts and use the relevant authorized workflow.";
        };
    }
}
