package com.warehouseos.prediction;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.warehouseos.copilot.PredictionGateway;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.prediction.PredictionDataset.SCOPE;

@Service
@Profile("local")
class PredictiveResults {
    enum Metric {
        DAILY_FORECAST(List.of()), INVENTORY_RISK(List.of("inventory.read","inbound.read","wave.read")),
        WAVE_ESTIMATE(List.of("wave.read","execution.read","inventory.read","outbound.read")),
        SHIPMENT_RISK(List.of("shipping.read","execution.read","outbound.read","wave.read")),
        SYSTEM_ANOMALIES(List.of("console.read","integration.read"));
        private final List<String> permissions;
        Metric(List<String> permissions) { this.permissions=permissions; }
    }
    enum Rating { USEFUL,INACCURATE,UNVERIFIED }
    record Feedback(@NotNull Rating rating,LocalDate businessDate,
                    @DecimalMin("0") @DecimalMax("1000000000000") @Digits(integer=13,fraction=6) BigDecimal actual) {}

    private static final Set<String> DEMAND_MODELS=Set.of("NAIVE","SEASONAL_NAIVE","SEASONAL_MEAN");
    private static final Set<String> WAVE_MODELS=Set.of("WAVE_CAPACITY","WAVE_RIDGE");
    private final OpsDatabase db;
    private final PredictionDataset datasets;
    private final ObjectMapper json;

    PredictiveResults(OpsDatabase db,PredictionDataset datasets,ObjectMapper json) {
        this.db=db;this.datasets=datasets;this.json=json;
    }

    @Transactional(timeout=10)
    public Map<String,Object> train(Scope scope,Map<String,Object> dataset,Map<String,Object> request,
            PredictionGateway.Result result,boolean wave) {
        var reply=result.body();
        String status=reply==null?"ENGINE_UNAVAILABLE":reply.path("status").asString("");
        boolean ready="READY".equals(status);
        var model=ready?reply.path("model").asString():null;
        var expectedModels=wave?WAVE_MODELS:DEMAND_MODELS;
        if (ready && (!expectedModels.contains(model) || reply.path("revision").asInt()!=1)) {
            throw PredictionDataset.unavailable("The engine returned an unsupported model.");
        }
        if (!ready && !Set.of("INSUFFICIENT_DATA","ENGINE_UNAVAILABLE").contains(status)) {
            throw PredictionDataset.unavailable("The engine did not return a recognized outcome.");
        }
        var summary=reply==null?json.valueToTree(v("status",status,"code",result.error())):reply.deepCopy();
        if (summary.isObject()) {
            var object=(tools.jackson.databind.node.ObjectNode)summary;
            object.remove(List.of("points","artifact","validation","test"));
        }
        var run=db.one("""
                INSERT INTO prediction.training_run(tenant_id,warehouse_id,dataset_id,model,model_revision,status,
                     request,summary,actor_id,correlation_id,latency_ms)
                VALUES (:tenant_id,:warehouse_id,:dataset,:model,:revision,:status,CAST(:request AS jsonb),CAST(:summary AS jsonb),
                    :actor,:correlation,:latency)
                RETURNING id,status,model,model_revision,latency_ms
                """,scope,v("dataset",dataset.get("id"),"model",model,"revision",ready?1:null,"status",status,"request",json.writeValueAsString(request),
                "summary",json.writeValueAsString(summary),"actor",db.actor(),"correlation",db.correlation(),"latency",result.latencyMs()),"Evaluation");
        long id=number(run,"id");
        var output=present(run);
        output.put("description",summary);
        if (ready) {
            persistMetrics(scope,id,reply.path("validation"),expectedModels,"VALIDATION");
            persistMetrics(scope,id,reply.path("test"),expectedModels,"TEST");
            output.put("validation",reply.path("validation"));
            output.put("test",reply.path("test"));
            if (wave) output.put("candidateId",Long.toString(candidate(scope,id,reply)));
            else output.putAll(forecast(scope,dataset,id,request,reply,summary));
        }
        db.audit("RECORD_EVALUATION","prediction_training",scope,null,v("id",id,"status",status,"model",model,"dataset",dataset.get("id")));
        return output;
    }

    private void persistMetrics(Scope scope,long id,JsonNode metrics,Set<String> models,String partition) {
        if (!metrics.isObject() || metrics.size()!=models.size()) throw PredictionDataset.unavailable("Evaluation metrics were incomplete.");
        for (String model:models) {
            var part=metrics.path(model);
            db.insert("prediction.evaluation_result",scope,v("run_id",id,"model",model,"model_revision",1,"partition",partition,
                    "observations",part.path("observations").asInt(),"mae",amount(part.path("mae")),
                    "rmse",amount(part.path("rmse")),"wape",part.path("wape").isNull()?null:amount(part.path("wape"))));
        }
    }

    private long candidate(Scope scope,long run,JsonNode result) {
        var artifact=result.path("artifact");
        if (!artifact.isObject() || artifact.size()!=3 || artifact.path("means").size()!=9
                || artifact.path("scales").size()!=9 || artifact.path("weights").size()!=10) {
            throw PredictionDataset.unavailable("The engine returned an incomplete model artifact.");
        }
        for (String field:List.of("means","scales","weights")) {
            if (artifact.path(field).valueStream().anyMatch(value->!value.isNumber() || !Double.isFinite(value.doubleValue())
                    || ("scales".equals(field) && value.doubleValue()<=0))) throw PredictionDataset.unavailable("The model artifact was invalid.");
        }
        String stable=(String)db.one("SELECT CAST(CAST(:artifact AS jsonb) AS text) AS canonical",scope,
                v("artifact",json.writeValueAsString(artifact)),"Model checksum input").get("canonical");
        var candidate=db.one("""
                INSERT INTO prediction.model_candidate(tenant_id,warehouse_id,run_id,family,artifact,checksum,validation_supported)
                VALUES (:tenant_id,:warehouse_id,:run,'WAVE',CAST(:artifact AS jsonb),:checksum,:supported) RETURNING id
                """,scope,v("run",run,"artifact",stable,"checksum",db.fingerprint(stable),"supported",result.path("validated").asBoolean()),"Model candidate");
        long id=number(candidate,"id");
        appendState(scope,id,1,"CANDIDATE","Locally trained and evaluated");
        return id;
    }

    void appendState(Scope scope,long id,long revision,String state,String reason) {
        db.insert("prediction.model_state",scope,v("candidate_id",id,"revision",revision,"state",state,"reason",reason,
                "actor_id",db.actor(),"correlation_id",db.correlation()));
    }

    private Map<String,Object> forecast(Scope scope,Map<String,Object> dataset,long run,Map<String,Object> request,
            JsonNode result,JsonNode summary) {
        int horizon=(int)request.get("horizon");
        var points=result.path("points");
        if (!points.isArray() || points.size()!=horizon) throw PredictionDataset.unavailable("The forecast horizon did not match the request.");
        var saved=save(scope,Metric.DAILY_FORECAST,(String)result.path("model").asString(),run,dataset.get("item_id"),null,null,null,
                datasets.calendar(scope).observed(),v("result",summary,"datasetId",Long.toString(number(dataset,"id")),
                "origin",dataset.get("origin"),"featureRevision",dataset.get("feature_revision")));
        long predictionId=Long.parseLong((String)saved.get("id"));
        var date=((java.sql.Date)dataset.get("last_date")).toLocalDate();
        for (var point:points) {
            date=date.plusDays(1);
            if (!date.toString().equals(point.path("date").asString())) throw PredictionDataset.unavailable("A forecast date did not match the request.");
            var lower=point.path("lower"); var upper=point.path("upper");
            db.insert("prediction.forecast",scope,v("prediction_id",predictionId,"business_date",date,"expected",amount(point.path("value")),
                    "lower_bound",lower.isNull()?null:amount(lower),"upper_bound",upper.isNull()?null:amount(upper)));
        }
        return v("predictionId",saved.get("id"),"points",points);
    }

    Map<String,Object> save(Scope scope,Metric metric,String model,Long run,Object item,Long wave,Long shipment,Long candidate,
            OffsetDateTime observed,Map<String,Object> evidence) {
        datasets.ensureWarehouse(scope);
        var stored=db.one("""
                INSERT INTO prediction.prediction(tenant_id,warehouse_id,run_id,metric,item_id,wave_id,shipment_id,candidate_id,model,
                    model_revision,as_of,evidence,actor_id,correlation_id)
                VALUES (:tenant_id,:warehouse_id,:run,:metric,:item,:wave,:shipment,:candidate,:model,1,:observed,
                    CAST(:evidence AS jsonb),:actor,:correlation)
                RETURNING id,metric,model,model_revision,as_of,candidate_id,correlation_id
                """,scope,v("run",run,"metric",metric.name(),"item",item,"wave",wave,"shipment",shipment,"candidate",candidate,
                "model",model,"observed",observed,"evidence",json.writeValueAsString(evidence),"actor",db.actor(),"correlation",db.correlation()),
                "Prediction");
        db.audit("RECORD_PREDICTION","prediction",scope,null,v("id",stored.get("id"),"metric",metric,"model",model));
        var result=present(stored);
        result.put("evidence",evidence);
        return result;
    }

    void observation(Scope scope,String operation,String outcome,Long prediction,int latency,Map<String,Object> features) {
        datasets.ensureWarehouse(scope);
        db.execute("""
                INSERT INTO prediction.serving_observation(tenant_id,warehouse_id,operation,outcome,prediction_id,latency_ms,
                    feature_values,actor_id,correlation_id)
                VALUES (:tenant_id,:warehouse_id,:operation,:outcome,:prediction,:latency,CAST(:features AS jsonb),:actor,:correlation)
                """,scope,v("operation",operation,"outcome",outcome,"prediction",prediction,"latency",latency,
                "features",json.writeValueAsString(features),"actor",db.actor(),"correlation",db.correlation()));
    }

    void access(Scope scope,Metric metric) {
        metric.permissions.forEach(permission->datasets.require(scope,permission));
    }

    Map<String,Object> load(Scope scope,long id) {
        var row=db.one("SELECT *,evidence::text AS evidence_json FROM prediction.prediction"+SCOPE+" AND id=:id",
                scope,v("id",id),"Prediction");
        var metric=Metric.valueOf((String)row.get("metric"));
        access(scope,metric);
        if (metric==Metric.DAILY_FORECAST) {
            var run=db.one("SELECT dataset_id FROM prediction.training_run"+SCOPE+" AND id=:run",scope,v("run",row.get("run_id")),"Training run");
            datasets.load(scope,number(run,"dataset_id"));
        }
        var result=present(row);
        result.put("evidence",json.readTree((String)result.remove("evidence_json")));
        return result;
    }

    @Transactional(timeout=6)
    public Map<String,Object> details(Scope scope,long id) {
        var result=load(scope,id);
        if ("DAILY_FORECAST".equals(result.get("metric"))) {
            result.put("points",db.rows("""
                    SELECT business_date,expected,lower_bound,upper_bound FROM prediction.forecast
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND prediction_id=:id ORDER BY business_date
                    """,scope,v("id",id)).stream().map(OpsDatabase::present).toList());
        }
        result.put("feedback",db.rows("""
                SELECT rating,business_date,actual,expected,created_at FROM prediction.feedback
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND prediction_id=:id ORDER BY id DESC LIMIT 25
                """,scope,v("id",id)).stream().map(OpsDatabase::present).toList());
        if (db.can(scope,"support.read")) result.put("incidents",db.rows("""
                SELECT incident_id FROM prediction.incident_evidence WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND prediction_id=:id ORDER BY incident_id DESC LIMIT 20
                """,scope,v("id",id)).stream().map(OpsDatabase::present).toList());
        db.audit("READ_RECOMMENDATION","prediction",scope,null,v("id",id,"metric",result.get("metric")));
        return result;
    }

    @Transactional(timeout=6)
    public Map<String,Object> feedback(Scope scope,long id,Feedback input) {
        var record=load(scope,id);
        BigDecimal expected=null;
        if (input.actual()!=null) {
            var metric=Metric.valueOf((String)record.get("metric"));
            if (metric==Metric.DAILY_FORECAST) {
                if (input.businessDate()==null || !input.businessDate().isBefore(datasets.calendar(scope).today())) {
                    throw invalid("An actual needs a closed forecast business date.");
                }
                var point=db.one("SELECT expected FROM prediction.forecast"+SCOPE+" AND prediction_id=:id AND business_date=:date",
                        scope,v("id",id,"date",input.businessDate()),"Forecast date");
                expected=(BigDecimal)point.get("expected");
            } else if (Set.of(Metric.WAVE_ESTIMATE,Metric.SHIPMENT_RISK).contains(metric)) {
                if (input.businessDate()!=null) throw invalid("Report a duration without a forecast business date.");
                var evidence=(JsonNode)record.get("evidence");
                if (!evidence.path("result").path("minutes").isNumber()) throw invalid("No duration estimate was available.");
                expected=amount(evidence.path("result").path("minutes"));
            } else throw invalid("This result accepts qualitative feedback.");
            if (db.count("SELECT count(*) FROM prediction.feedback"+SCOPE+" AND prediction_id=:id AND actual IS NOT NULL"
                    +" AND business_date IS NOT DISTINCT FROM CAST(:date AS date)",scope,v("id",id,"date",input.businessDate()))>0) {
                throw conflict("An actual outcome is already recorded for this prediction date.");
            }
        } else if (input.businessDate()!=null) throw invalid("Supply an actual outcome for the selected business date.");
        var saved=db.insert("prediction.feedback",scope,v("prediction_id",id,"rating",input.rating().name(),"business_date",input.businessDate(),
                "actual",input.actual(),"expected",expected,"actor_id",db.actor(),"correlation_id",db.correlation()));
        db.audit("RECORD_FEEDBACK","prediction",scope,null,v("id",id,"rating",input.rating(),"actualReported",input.actual()!=null));
        return present(saved);
    }

    Map<String,Object> summary(Map<String,Object> record) {
        var evidence=(JsonNode)record.get("evidence");
        var data=evidence.path("result");
        var output=v("id",record.get("id"),"metric",record.get("metric"),"model",record.get("model"),"model_revision",record.get("model_revision"),
                "origin",evidence.path("origin").asString(),"status",data.path("status").asString(),"as_of",record.get("as_of"));
        for (var field:List.of("kind","shortage","minutes","baseline_minutes","risk","deadline_risk","uncertainty","reason")) {
            var value=data.path(field);
            if (value.isNumber() || value.isString()) output.put(field,value);
        }
        if ("SYSTEM_ANOMALIES".equals(record.get("metric"))) output.put("anomaly_count",
                data.path("results").valueStream().filter(item->"ANOMALY".equals(item.path("status").asString())).count());
        if (record.get("points") instanceof List<?> points && !points.isEmpty() && points.getFirst() instanceof Map<?,?> first) {
            output.put("first_date",first.get("business_date"));output.put("first_expected",first.get("expected"));
        }
        return output;
    }

    ResultPage<Map<String,Object>> list(Scope scope,CatalogPagination page,Metric metric) {
        if (metric!=null) access(scope,metric);
        var paging=page.toPageRequest();
        var permitted=java.util.Arrays.stream(Metric.values()).filter(m->m.permissions.stream().allMatch(p->db.can(scope,p)))
                .map(Enum::name).toList();
        var args=v("metric",metric==null?"":metric.name(),"types",permitted,"outbound",db.can(scope,"outbound.read"),
                "limit",paging.getPageSize(),"offset",paging.getOffset());
        String from="""
                FROM prediction.prediction p
                LEFT JOIN prediction.training_run r ON (r.tenant_id,r.warehouse_id,r.id)=(p.tenant_id,p.warehouse_id,p.run_id)
                LEFT JOIN prediction.dataset d ON (d.tenant_id,d.warehouse_id,d.id)=(r.tenant_id,r.warehouse_id,r.dataset_id)
                WHERE p.tenant_id=:tenant_id AND p.warehouse_id=:warehouse_id AND (:metric='' OR p.metric=:metric)
                  AND p.metric IN (:types) AND (p.metric<>'DAILY_FORECAST' OR d.origin='SYNTHETIC' OR :outbound)
                """;
        var items=db.rows("""
                SELECT p.id,p.metric,p.model,p.model_revision,p.as_of,p.candidate_id,
                    p.evidence->>'origin' AS origin,p.evidence->'result'->>'status' AS status,
                    p.evidence->'result'->>'kind' AS kind,p.evidence->'result'->>'minutes' AS minutes,
                    p.evidence->'result'->>'risk' AS risk,p.evidence->'result'->>'shortage' AS shortage
                """+from+" ORDER BY p.id DESC LIMIT :limit OFFSET :offset",scope,args);
        for (var row:items) db.audit("READ_RECOMMENDATION","prediction",scope,null,v("id",row.get("id"),"metric",row.get("metric")));
        return ResultPage.of(items.stream().map(OpsDatabase::present).toList(),paging,db.count("SELECT count(*) "+from,scope,args));
    }

    List<Map<String,Object>> runs(Scope scope,long dataset) {
        datasets.load(scope,dataset);
        return db.rows("SELECT id,status,model,model_revision,latency_ms,created_at FROM prediction.training_run"+SCOPE+
                " AND dataset_id=:dataset ORDER BY id DESC LIMIT 30",scope,v("dataset",dataset)).stream().map(OpsDatabase::present).toList();
    }

    Map<String,Object> runDetails(Scope scope,long id) {
        var row=db.one("SELECT id,dataset_id,status,model,model_revision,latency_ms,created_at,request::text AS input,summary::text AS output"
                +" FROM prediction.training_run"+SCOPE+" AND id=:id",scope,v("id",id),"Evaluation");
        datasets.load(scope,number(row,"dataset_id"));
        var result=present(row);
        result.put("input",json.readTree((String)row.get("input")));
        result.put("output",json.readTree((String)row.get("output")));
        result.put("metrics",db.rows("SELECT model,partition,observations,mae,rmse,wape FROM prediction.evaluation_result"+SCOPE+
                " AND run_id=:id ORDER BY partition,model",scope,v("id",id)).stream().map(OpsDatabase::present).toList());
        return result;
    }

    static BigDecimal amount(JsonNode value) {
        if (!value.isNumber() || !Double.isFinite(value.doubleValue()) || value.decimalValue().signum()<0) {
            throw PredictionDataset.unavailable("The engine returned an invalid measurement.");
        }
        return value.decimalValue();
    }
}
