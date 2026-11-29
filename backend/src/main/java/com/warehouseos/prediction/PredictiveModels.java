package com.warehouseos.prediction;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.warehouseos.copilot.CopilotRedaction;
import com.warehouseos.copilot.PredictionGateway;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static com.warehouseos.copilot.PredictionGateway.Operation.*;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.prediction.PredictionDataset.SCOPE;

@Service
@Profile("local")
class PredictiveModels {
    record Demand(@NotNull PredictionDataset.Series series,@Min(1) @Max(31) int horizon,@Min(2) @Max(31) int season) {}
    enum Stage { VALIDATED,APPROVED,ACTIVE,RETIRED }
    record Decision(@NotNull Stage state,@NotBlank @Size(max=280) String reason) {}
    record Active(long id,JsonNode artifact) {}

    private final OpsDatabase db;
    private final PredictionDataset datasets;
    private final PredictiveResults results;
    private final PredictionGateway engine;
    private final ObjectMapper json;

    PredictiveModels(OpsDatabase db,PredictionDataset datasets,PredictiveResults results,PredictionGateway engine,ObjectMapper json) {
        this.db=db;this.datasets=datasets;this.results=results;this.engine=engine;this.json=json;
    }

    Map<String,Object> forecast(Scope scope,long id,Demand command) {
        var dataset=datasets.load(scope,id);
        if (command.series()==PredictionDataset.Series.OPERATIONS ||
                (command.series()==PredictionDataset.Series.ITEM_DEMAND && !List.of("ITEM_DEMAND","SYNTHETIC").contains(
                        "SYNTHETIC".equals(dataset.get("origin"))?"SYNTHETIC":dataset.get("series"))) ||
                (command.series()==PredictionDataset.Series.ORDER_VOLUME && "ITEM_DEMAND".equals(dataset.get("series"))
                        && !"SYNTHETIC".equals(dataset.get("origin")))) {
            throw invalid("Choose a demand series supplied by this dataset.");
        }
        String key=command.series()==PredictionDataset.Series.ITEM_DEMAND?"item_demand":"order_volume";
        var values=datasets.features(scope,id).stream().map(feature-> {
            var node=feature.features().path(key);
            return node.isNumber()?node.decimalValue():null;
        }).toList();
        var request=v("series",command.series(),"horizon",command.horizon(),"season",command.season());
        var result=engine.run(scope,FORECAST,v("series",command.series(),"horizon",command.horizon(),"season",command.season(),
                "first_date",((java.sql.Date)dataset.get("first_date")).toLocalDate(),"values",values));
        return results.train(scope,dataset,request,result,false);
    }

    Map<String,Object> trainWave(Scope scope,long id) {
        var dataset=datasets.load(scope,id);
        if (!"OPERATIONS".equals(dataset.get("series"))) throw invalid("Choose an operations dataset.");
        var examples=new ArrayList<JsonNode>();
        var features=datasets.features(scope,id);
        for (var feature:features.subList(Math.max(0,features.size()-150),features.size())) {
            for (var example:feature.features().path("wave_examples")) examples.add(example);
        }
        var end=((java.sql.Date)dataset.get("last_date")).toLocalDate().plusDays(1);
        String cutoff=end.atStartOfDay("SYNTHETIC".equals(dataset.get("origin"))?java.time.ZoneOffset.UTC:
                ZoneId.of((String)dataset.get("time_zone"))).toInstant().toString();
        var result=engine.run(scope,TRAIN_WAVE,v("examples",examples,"cutoff",cutoff));
        return results.train(scope,dataset,v("algorithm","WAVE_RIDGE","max_examples",450,"examples",examples.size(),"cutoff",cutoff,
                "ridge_penalty",2),result,true);
    }

    List<Map<String,Object>> models(Scope scope) {
        boolean canReadOperational=canReadOperational(scope);
        return db.rows("""
                SELECT m.id,m.run_id,m.family,m.checksum,m.validation_supported,m.state,m.revision,m.state_at,d.origin,d.id AS dataset_id,
                    d.feature_revision,r.model,r.model_revision,
                    (m.state='ACTIVE' AND m.state_at<=statement_timestamp()-interval '180 days') AS stale
                FROM prediction.current_model m JOIN prediction.training_run r
                  ON (r.tenant_id,r.warehouse_id,r.id)=(m.tenant_id,m.warehouse_id,m.run_id)
                JOIN prediction.dataset d ON (d.tenant_id,d.warehouse_id,d.id)=(r.tenant_id,r.warehouse_id,r.dataset_id)
                WHERE m.tenant_id=:tenant_id AND m.warehouse_id=:warehouse_id AND (d.origin='SYNTHETIC' OR :operational)
                ORDER BY m.id DESC LIMIT 30
                """,scope,v("operational",canReadOperational)).stream().map(OpsDatabase::present).toList();
    }

    private boolean canReadOperational(Scope scope) {
        return List.of("outbound.read","inbound.read","inventory.read","wave.read","execution.read","shipping.read",
                "console.read","integration.read").stream().allMatch(permission->db.can(scope,permission));
    }

    Map<String,Object> model(Scope scope,long id) {
        var row=current(scope,id);
        datasets.load(scope,number(row,"dataset_id"));
        var response=present(row);
        response.put("history",db.rows("""
                SELECT revision,state,reason,actor_id,created_at,correlation_id FROM prediction.model_state
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND candidate_id=:id ORDER BY revision
                """,scope,v("id",id)).stream().map(OpsDatabase::present).toList());
        response.put("evaluation",results.runDetails(scope,number(row,"run_id")));
        return response;
    }

    private Map<String,Object> current(Scope scope,long id) {
        return db.one("""
                SELECT m.id,m.run_id,m.family,m.checksum,m.validation_supported,m.state,m.revision,m.state_at,d.origin,d.id AS dataset_id
                FROM prediction.current_model m JOIN prediction.training_run r
                  ON (r.tenant_id,r.warehouse_id,r.id)=(m.tenant_id,m.warehouse_id,m.run_id)
                JOIN prediction.dataset d ON (d.tenant_id,d.warehouse_id,d.id)=(r.tenant_id,r.warehouse_id,r.dataset_id)
                WHERE m.tenant_id=:tenant_id AND m.warehouse_id=:warehouse_id AND m.id=:id
                """,scope,v("id",id),"Model version");
    }

    @Transactional(timeout=7)
    public Map<String,Object> decide(Scope scope,long id,String expected,Decision decision) {
        db.rows("""
                SELECT pg_advisory_xact_lock(hashtextextended(
                    concat('warehouseos prediction lifecycle ', :tenant_id, ':', :warehouse_id),0))
                """,scope,Map.of());
        var current=current(scope,id);
        datasets.load(scope,number(current,"dataset_id"));
        long revision=number(current,"revision");
        match(expected,revision);
        String state=(String)current.get("state");
        boolean transition=switch (decision.state()) {
            case VALIDATED -> "CANDIDATE".equals(state) && Boolean.TRUE.equals(current.get("validation_supported"));
            case APPROVED -> "VALIDATED".equals(state);
            case ACTIVE -> "APPROVED".equals(state) && "OPERATIONAL".equals(current.get("origin"));
            case RETIRED -> !"RETIRED".equals(state);
        };
        if (!transition) throw conflict("This model version does not satisfy the requested lifecycle transition.");
        if (decision.state()==Stage.ACTIVE && db.count("SELECT count(*) FROM prediction.current_model"+SCOPE+
                " AND family='WAVE' AND state='ACTIVE'",scope,Map.of())!=0) {
            throw conflict("Retire the current active version before activating another.");
        }
        String reason=CopilotRedaction.text(decision.reason(),280);
        if (reason.isBlank()) throw invalid("Enter a model decision reason.");
        results.appendState(scope,id,revision+1,decision.state().name(),reason);
        db.audit("MODEL_"+decision.state(),"prediction_model",scope,v("id",id,"state",state),
                v("id",id,"state",decision.state(),"revision",revision+1));
        return present(current(scope,id));
    }

    Active activeWave(Scope scope) {
        var row=db.optional("""
                SELECT m.id,c.artifact::text AS artifact,c.checksum FROM prediction.current_model m
                JOIN prediction.model_candidate c ON (c.tenant_id,c.warehouse_id,c.id)=(m.tenant_id,m.warehouse_id,m.id)
                JOIN prediction.training_run r ON (r.tenant_id,r.warehouse_id,r.id)=(m.tenant_id,m.warehouse_id,m.run_id)
                JOIN prediction.dataset d ON (d.tenant_id,d.warehouse_id,d.id)=(r.tenant_id,r.warehouse_id,r.dataset_id)
                WHERE m.tenant_id=:tenant_id AND m.warehouse_id=:warehouse_id AND m.state='ACTIVE' AND m.family='WAVE'
                   AND d.origin='OPERATIONAL' AND m.state_at>statement_timestamp()-interval '180 days'
                """,scope,Map.of());
        if (row==null) return null;
        String artifact=(String)row.get("artifact");
        return db.fingerprint(artifact).equals(row.get("checksum"))?new Active(number(row,"id"),json.readTree(artifact)):null;
    }
}
