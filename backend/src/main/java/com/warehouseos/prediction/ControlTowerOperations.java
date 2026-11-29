package com.warehouseos.prediction;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.warehouseos.copilot.PredictionGateway;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static com.warehouseos.copilot.PredictionGateway.Operation.*;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.prediction.PredictionDataset.SCOPE;
import static com.warehouseos.prediction.PredictiveResults.Metric.*;

@Service
@Profile("local")
class ControlTowerOperations {
    record Inventory(@Positive long itemId,@Min(1) @Max(31) int days,@Positive Long forecastId,
                     @DecimalMin("0") @DecimalMax("1000000000") BigDecimal scenarioDemand,
                     @Min(1) @Max(3650) int agingDays) {}
    record Capacity(@Min(1) @Max(100) int workers,@NotNull @DecimalMin("0.01") @DecimalMax("1000000") BigDecimal unitsPerHour,
                    @NotNull @DecimalMin("0.01") @DecimalMax("1000000") BigDecimal tasksPerHour) {}
    record Labor(@Positive long waveId,@NotNull @DecimalMin("0.01") @DecimalMax("1000000") BigDecimal unitsPerHour,
                 @NotNull @Size(min=1,max=20) List<@Valid @NotNull Picker> pickers) {}
    record Picker(@Positive long id,@Min(1) @Max(1440) int minutes,@NotNull @Size(min=1,max=50) List<@NotNull @Positive Long> zones) {}

    private static final List<String> METER_NAMES=List.of("job_duration_seconds","job_failure_rate","queue_age_seconds","integration_failures",
            "retry_count","integration_backlog","outbox_backlog","delivery_latency_seconds","heartbeat_failures");
    private static final String PICKERS_SQL="""
            SELECT DISTINCT u.id,u.display_name FROM iam.user_profile u JOIN iam.user_role r ON r.user_id=u.id
              JOIN iam.role_permission rp ON rp.role_id=r.role_id JOIN iam.permission_master p ON p.id=rp.permission_id
            WHERE u.enabled AND u.kind='PERSON' AND p.code='execution.pick'
             AND (r.scope='GLOBAL' OR (r.tenant_id=:tenant_id AND (r.scope='TENANT' OR r.warehouse_id=:warehouse_id)))
            """;
    private final OpsDatabase db;
    private final PredictionDataset datasets;
    private final PredictiveResults results;
    private final PredictiveModels models;
    private final PredictionGateway engine;
    private final ObjectMapper json;

    ControlTowerOperations(OpsDatabase db,PredictionDataset datasets,PredictiveResults results,PredictiveModels models,
                           PredictionGateway engine,ObjectMapper json) {
        this.db=db;this.datasets=datasets;this.results=results;this.models=models;this.engine=engine;this.json=json;
    }

    @Transactional(isolation=Isolation.REPEATABLE_READ,timeout=12)
    public Map<String,Object> inventory(Scope scope,Inventory input) {
        results.access(scope,INVENTORY_RISK);
        datasets.require(scope,"wave.read");
        if (input.forecastId()!=null && input.scenarioDemand()!=null) throw invalid("Choose a forecast or a scenario demand assumption.");
        var calendar=datasets.calendar(scope);
        var item=datasets.item(scope,input.itemId());
        var args=v("item",input.itemId(),"today",calendar.today(),"through",calendar.today().plusDays(input.days()-1),
                "age",calendar.observed().minusDays(input.agingDays()));
        var stock=db.one("""
                SELECT COALESCE(sum(quantity),0) AS physical,COALESCE(sum(allocatable_quantity),0) AS available,
                    COALESCE(sum(reserved_quantity),0) AS reserved,COALESCE(sum(held_quantity),0) AS held,
                    COALESCE(sum(quantity) FILTER (WHERE received_at<=:age),0) AS aging_units
                FROM inventory.position WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND item_id=:item
                """,scope,args,"Inventory snapshot");
        var receipts=db.one("""
                SELECT COALESCE(sum(greatest(l.ordered_base-l.received_base,0)),0) AS receipts
                FROM inbound.purchase_order_line l JOIN inbound.purchase_order o
                  ON (l.tenant_id,l.warehouse_id,l.purchase_order_id)=(o.tenant_id,o.warehouse_id,o.id)
                WHERE l.tenant_id=:tenant_id AND l.warehouse_id=:warehouse_id AND l.item_id=:item
                  AND o.expected_date BETWEEN :today AND :through AND o.status IN ('OPEN','PARTIAL')
                """,scope,args,"Expected receipts");
        var need=db.one("""
                SELECT COALESCE(sum(r.reserve_quantity),0) AS replenishment_units
                FROM wave.replenishment_requirement r JOIN wave.wave_header w
                  ON (w.tenant_id,w.warehouse_id,w.id,w.active_plan_id)=(r.tenant_id,r.warehouse_id,r.wave_id,r.plan_id)
                JOIN wave.shortage s ON (s.tenant_id,s.warehouse_id,s.id)=(r.tenant_id,r.warehouse_id,r.shortage_id)
                JOIN wave.plan_detail d ON (d.tenant_id,d.warehouse_id,d.id)=(s.tenant_id,s.warehouse_id,s.detail_id)
                WHERE w.tenant_id=:tenant_id AND w.warehouse_id=:warehouse_id AND d.item_id=:item AND w.status IN ('PLANNED','PLAN_FAILED')
                """,scope,args,"Open replenishment reviews");
        BigDecimal demand=input.scenarioDemand();
        if (input.forecastId()!=null) {
            var forecast=results.load(scope,input.forecastId());
            if (!"DAILY_FORECAST".equals(forecast.get("metric")) || !Long.toString(input.itemId()).equals(forecast.get("item_id"))
                    || !"OPERATIONAL".equals(((JsonNode)forecast.get("evidence")).path("origin").asString())) {
                throw invalid("Choose an operational item demand forecast for this warehouse and item.");
            }
            var projected=db.one("""
                    SELECT count(*) AS days,sum(expected) AS demand FROM prediction.forecast
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND prediction_id=:prediction
                      AND business_date BETWEEN :today AND :through
                    """,scope,v("prediction",input.forecastId(),"today",args.get("today"),"through",args.get("through")),"Demand coverage");
            if (number(projected,"days")==input.days()) demand=(BigDecimal)projected.get("demand");
        }
        stock.putAll(receipts);
        stock.putAll(need);
        stock.put("forecast_demand",demand);
        stock.put("safety_stock",item.get("min_quantity"));
        var response=engine.run(scope,INVENTORY,stock);
        var result=response.body()==null?inventoryFallback(stock):response.body();
        return persist(scope,INVENTORY_RISK,INVENTORY,"INVENTORY_COVERAGE",input.itemId(),null,null,null,calendar.observed(),response,result,stock,
                v("demandSource",input.forecastId()!=null?"OPERATIONAL_FORECAST":input.scenarioDemand()!=null?"SCENARIO_ASSUMPTION":"UNAVAILABLE",
                  "forecastId",input.forecastId(),"baseUom",item.get("base_uom"),"assignmentRevision",item.get("version"),
                  "agingDays",input.agingDays(),"days",input.days()));
    }

    private JsonNode inventoryFallback(Map<String,Object> features) {
        var demand=(BigDecimal)features.get("forecast_demand");
        var safety=(BigDecimal)features.get("safety_stock");
        var aging=(BigDecimal)features.get("aging_units");
        var projected=demand==null?null:decimal(features,"available").add(decimal(features,"receipts")).subtract(demand);
        var shortage=projected==null?null:projected.negate().max(BigDecimal.ZERO);
        var gap=projected==null || safety==null?null:safety.subtract(projected).max(BigDecimal.ZERO);
        return json.valueToTree(v("status",projected==null?"INSUFFICIENT_DATA":"READY","kind","DETERMINISTIC_FALLBACK",
                "projected_stock",projected,"shortage",shortage,"safety_gap",gap,"stockout_risk",shortage!=null && shortage.signum()>0,
                "aging_alert",aging.signum()>0,"aging_units",aging,
                "expected_receipts_unconfirmed",features.get("receipts"),"recommended_review_quantity",
                shortage==null?null:shortage.max(gap==null?BigDecimal.ZERO:gap).max(decimal(features,"replenishment_units"))));
    }

    @Transactional(isolation=Isolation.REPEATABLE_READ,timeout=12)
    public Map<String,Object> wave(Scope scope,long waveId,Capacity capacity) {
        results.access(scope,WAVE_ESTIMATE);
        var calendar=datasets.calendar(scope);
        var wave=db.find("wave.wave_header",scope,waveId);
        var workload=db.one("""
                SELECT count(DISTINCT d.order_id) AS orders,count(*) AS lines,COALESCE(sum(d.quantity),0) AS units,
                      min(o.late_ship_date) AS latest_day FROM wave.wave_demand d
                JOIN outbound.outbound_order o ON (o.tenant_id,o.warehouse_id,o.id)=(d.tenant_id,d.warehouse_id,d.order_id)
                WHERE d.tenant_id=:tenant_id AND d.warehouse_id=:warehouse_id AND d.wave_id=:wave
                """,scope,v("wave",waveId),"Wave demand");
        var latest=(java.sql.Date)workload.remove("latest_day");
        OffsetDateTime deadline=latest==null?null:latest.toLocalDate().plusDays(1).atStartOfDay(calendar.zone()).toOffsetDateTime();
        var actual=db.one("""
                SELECT count(*) FILTER (WHERE a.active AND t.status NOT IN ('COMPLETED','CANCELLED')) AS tasks,
                       COALESCE(sum(r.remaining_quantity) FILTER (WHERE a.active AND t.status NOT IN ('COMPLETED','CANCELLED')),0) AS units
                FROM wave.pick_detail d JOIN task.work_task t ON (d.tenant_id,d.warehouse_id,d.task_id)=(t.tenant_id,t.warehouse_id,t.id)
                JOIN wave.allocation_result a ON (d.tenant_id,d.warehouse_id,d.allocation_id)=(a.tenant_id,a.warehouse_id,a.id)
                JOIN inventory.reservation r ON (r.tenant_id,r.warehouse_id,r.id)=(a.tenant_id,a.warehouse_id,a.reservation_id)
                WHERE d.tenant_id=:tenant_id AND d.warehouse_id=:warehouse_id AND d.wave_id=:wave
                """,scope,v("wave",waveId),"Wave tasks");
        if ("RELEASED".equals(wave.get("status"))) {
            workload.put("tasks",actual.get("tasks"));
            workload.put("units",actual.get("units"));
        } else workload.put("tasks",workload.get("lines"));
        var planArgs=v("wave",waveId,"plan",wave.get("active_plan_id"));
        workload.put("shortages",db.count("SELECT count(*) FROM wave.shortage"+SCOPE+" AND wave_id=:wave AND plan_id=:plan",scope,planArgs));
        workload.put("replenishments",db.count("SELECT count(*) FROM wave.replenishment_requirement"+SCOPE+
                " AND wave_id=:wave AND plan_id=:plan",scope,planArgs));
        workload.putAll(v("workers",capacity.workers(),"units_per_hour",capacity.unitsPerHour(),"tasks_per_hour",capacity.tasksPerHour()));

        Double remaining=minutes(calendar.observed(),deadline);
        double baseline=60*Math.max(((Number)workload.get("units")).doubleValue()/capacity.unitsPerHour().doubleValue(),
                number(workload,"tasks")/capacity.tasksPerHour().doubleValue())/capacity.workers()+4*number(workload,"replenishments");
        // The initial operational training projection uses release-time features and a documented one-worker workload.
        boolean comparable=capacity.workers()==1 && capacity.unitsPerHour().compareTo(BigDecimal.valueOf(45))==0
                && capacity.tasksPerHour().compareTo(BigDecimal.valueOf(28))==0 && !"RELEASED".equals(wave.get("status"));
        var active=comparable?models.activeWave(scope):null;
        var response=engine.run(scope,WAVE,v("workload",workload,"available_minutes",remaining,"artifact",active==null?null:active.artifact()));
        var result=response.body()==null?json.valueToTree(v("status","READY","kind","DETERMINISTIC_FALLBACK","minutes",baseline,
                "baseline_minutes",baseline,"deadline_risk",remaining==null?"DEADLINE_MISSING":remaining<baseline?"AT_RISK":"WITHIN_ESTIMATE")):response.body();
        boolean trained=active!=null && response.body()!=null && "TRAINED".equals(response.body().path("kind").asString());
        return persist(scope,WAVE_ESTIMATE,WAVE,trained?"WAVE_RIDGE":"WAVE_CAPACITY",null,waveId,null,trained?active.id():null,
                calendar.observed(),response,result,workload,v("deadline",deadline,"warehouseZone",calendar.zone().getId(),
                "waveRevision",wave.get("version"),"planId",wave.get("active_plan_id"),"capacitySource","OPERATOR_ASSUMPTION"));
    }

    @Transactional(isolation=Isolation.REPEATABLE_READ,timeout=12)
    public Map<String,Object> shipment(Scope scope,long id,Capacity capacity) {
        results.access(scope,SHIPMENT_RISK);
        var shipment=db.find("shipping.shipment",scope,id);
        var calendar=datasets.calendar(scope);
        var deadline=timestamp(shipment.get("ends_at"));
        Double remaining=minutes(calendar.observed(),deadline);
        var workload=db.one("""
                WITH lines AS (
                   SELECT DISTINCT order_id,line_id FROM shipping.shipment_line
                   WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND shipment_id=:id
                )
                SELECT CASE WHEN EXISTS(SELECT 1 FROM lines) THEN (
                    SELECT count(DISTINCT p.task_id) FROM lines l JOIN wave.allocation_result a
                      ON (a.tenant_id,a.warehouse_id,a.order_id,a.line_id)=(:tenant_id,:warehouse_id,l.order_id,l.line_id) AND a.active
                    JOIN wave.pick_detail p ON (p.tenant_id,p.warehouse_id,p.allocation_id)=(a.tenant_id,a.warehouse_id,a.id)
                    JOIN task.work_task t ON (t.tenant_id,t.warehouse_id,t.id)=(p.tenant_id,p.warehouse_id,p.task_id)
                    WHERE t.status NOT IN ('COMPLETED','CANCELLED')
                ) END AS remaining_picks,
                CASE WHEN EXISTS(SELECT 1 FROM lines) THEN (
                    SELECT count(*) FROM lines l JOIN outbound.order_fulfillment f
                      ON (f.tenant_id,f.warehouse_id,f.order_id,f.line_id)=(:tenant_id,:warehouse_id,l.order_id,l.line_id)
                    WHERE f.picked_quantity>f.packed_quantity
                ) END AS remaining_packs,
                (SELECT CASE WHEN count(*)>0 THEN count(*) FILTER (WHERE c.status NOT IN ('STAGED','LOADED','SHIPPED')) END
                  FROM shipping.shipment_carton s JOIN packing.carton c ON (c.tenant_id,c.warehouse_id,c.id)=(s.tenant_id,s.warehouse_id,s.carton_id)
                  WHERE s.tenant_id=:tenant_id AND s.warehouse_id=:warehouse_id AND s.shipment_id=:id AND s.active) AS remaining_staging,
                (SELECT v.passed FROM loading.load_shipment s JOIN loading.load_header l
                   ON (l.tenant_id,l.warehouse_id,l.id)=(s.tenant_id,s.warehouse_id,s.load_id)
                 JOIN loading.verification v ON (v.tenant_id,v.warehouse_id,v.load_id,v.load_version)=(l.tenant_id,l.warehouse_id,l.id,l.version)
                  WHERE s.tenant_id=:tenant_id AND s.warehouse_id=:warehouse_id AND s.shipment_id=:id AND s.active
                  ORDER BY v.id DESC LIMIT 1) AS verification
                """,scope,v("id",id),"Shipment work projection");
        var baseline=db.one("""
                SELECT CASE WHEN count(*)>=5 THEN percentile_cont(.5) WITHIN GROUP (ORDER BY duration) END AS median,count(*) AS samples
                FROM (SELECT extract(epoch FROM (min(c.created_at)-s.created_at))/60 AS duration
                    FROM shipping.confirmation c JOIN shipping.shipment s
                      ON (s.tenant_id,s.warehouse_id,s.id)=(c.tenant_id,c.warehouse_id,c.shipment_id)
                    WHERE c.tenant_id=:tenant_id AND c.warehouse_id=:warehouse_id AND s.status='CONFIRMED'
                     AND c.created_at<=:observed GROUP BY s.id ORDER BY min(c.created_at) DESC LIMIT 100) recent
                """,scope,v("observed",calendar.observed()),"Historical confirmation durations");
        var median=(Number)baseline.get("median");
        Double historical=median==null?null:Math.max(0,median.doubleValue()-Duration.between(timestamp(shipment.get("created_at")),
                calendar.observed()).toSeconds()/60.0);
        workload.putAll(v("available_minutes",remaining,"workers",capacity.workers(),"tasks_per_hour",capacity.tasksPerHour(),
                "baseline_minutes",historical,"already_shipped","CONFIRMED".equals(shipment.get("status"))));
        var response=engine.run(scope,SHIPMENT,workload);
        if ("CANCELLED".equals(shipment.get("status"))) {
            response=new PredictionGateway.Result(json.valueToTree(v("status","OBSERVED","risk","CANCELLED")),null,response.latencyMs());
        }
        return persist(scope,SHIPMENT_RISK,SHIPMENT,"SHIPMENT_CAPACITY",null,null,id,null,calendar.observed(),response,
                response.body(),workload,v("deadline",deadline,"warehouseZone",calendar.zone().getId(),"shipmentRevision",shipment.get("version"),
                "historicalCases",baseline.get("samples"),"capacitySource","OPERATOR_ASSUMPTION"));
    }

    @Transactional(isolation=Isolation.REPEATABLE_READ,timeout=12)
    public Map<String,Object> monitor(Scope scope,int days) {
        results.access(scope,SYSTEM_ANOMALIES);
        datasets.access(scope,PredictionDataset.Origin.OPERATIONAL,PredictionDataset.Series.OPERATIONS);
        var calendar=datasets.calendar(scope);
        LocalDate last=calendar.today().minusDays(1);
        var history=datasets.operations(scope,last.minusDays(days),last,calendar);
        var actual=history.getLast().features();
        var metrics=METER_NAMES.stream().map(name->v("metric",name,"observed",nullable(actual.path(name)),
                "prior",history.subList(0,history.size()-1).stream().map(row->nullable(row.features().path(name))).toList())).toList();
        var response=engine.run(scope,MONITOR,v("metrics",metrics));
        var recent=new java.util.LinkedHashMap<String,Object>();
        METER_NAMES.forEach(name->recent.put(name,nullable(actual.path(name))));
        return persist(scope,SYSTEM_ANOMALIES,MONITOR,"ROLLING_MEDIAN",null,null,null,null,calendar.observed(),response,response.body(),
                v("closedDate",last,"priorDays",days),v("basis","CLOSED_WAREHOUSE_DAYS","evidence",recent));
    }

    @Transactional(isolation=Isolation.REPEATABLE_READ,timeout=12)
    public Map<String,Object> labor(Scope scope,Labor command) {
        results.access(scope,WAVE_ESTIMATE);
        datasets.require(scope,"inventory.read");
        var calendar=datasets.calendar(scope);
        var wave=db.find("wave.wave_header",scope,command.waveId());
        var rows=db.rows("""
                SELECT t.id,t.priority,t.assigned_actor_id,l.zone_id,p.quantity,
                     t.status='READY' AND r.status='ACTIVE' AND r.expires_at>:observed AND r.remaining_quantity>0
                       AND b.eligible AND NOT EXISTS (
                         SELECT 1 FROM task.execution_dependency dependency JOIN task.work_task pre
                           ON (pre.tenant_id,pre.warehouse_id,pre.id)=(dependency.tenant_id,dependency.warehouse_id,dependency.prerequisite_id)
                          WHERE (dependency.tenant_id,dependency.warehouse_id,dependency.task_id)=(t.tenant_id,t.warehouse_id,t.id)
                            AND pre.status<>'COMPLETED') AS ready
                FROM wave.pick_detail p JOIN task.work_task t ON (p.tenant_id,p.warehouse_id,p.task_id)=(t.tenant_id,t.warehouse_id,t.id)
                JOIN wave.allocation_result a ON (p.tenant_id,p.warehouse_id,p.allocation_id)=(a.tenant_id,a.warehouse_id,a.id)
                JOIN inventory.reservation r ON (r.tenant_id,r.warehouse_id,r.id)=(a.tenant_id,a.warehouse_id,a.reservation_id)
                JOIN inventory.position b ON (b.tenant_id,b.warehouse_id,b.id)=(r.tenant_id,r.warehouse_id,r.balance_id)
                JOIN facility.location_master l ON (l.warehouse_id,l.id)=(p.warehouse_id,p.location_id)
                WHERE p.tenant_id=:tenant_id AND p.warehouse_id=:warehouse_id AND p.wave_id=:wave
                    AND a.active AND t.status NOT IN ('COMPLETED','CANCELLED','IN_PROGRESS')
                ORDER BY t.priority,t.id LIMIT 101
                """,scope,v("wave",command.waveId(),"observed",calendar.observed()));
        if (rows.size()>100) throw invalid("Choose a wave with at most 100 outstanding pick tasks.");
        var pickers=new ArrayList<Map<String,Object>>();
        if (command.pickers().stream().map(Picker::id).distinct().count()!=command.pickers().size()) throw invalid("Supply each picker only once.");
        for (var picker:command.pickers()) {
            if (db.optional(PICKERS_SQL+" AND u.id=:id",scope,v("id",picker.id()))==null) {
                throw invalid("A picker lacks current authorization for this warehouse.");
            }
            long zones=db.count("SELECT count(*) FROM facility.warehouse_zone WHERE warehouse_id=:warehouse_id AND id IN (:zones)",
                    scope,v("zones",picker.zones()));
            if (zones!=picker.zones().size()) throw invalid("Choose distinct zones belonging to the current warehouse.");
            pickers.add(v("id",Long.toString(picker.id()),"zones",picker.zones().stream().map(Object::toString).toList(),
                    "available_minutes",picker.minutes()));
        }
        var tasks=rows.stream().map(row->v("id",row.get("id").toString(),"priority",row.get("priority"),"zone",row.get("zone_id").toString(),
                "minutes",Math.max(1,Math.ceil(60*decimal(row,"quantity").doubleValue()/command.unitsPerHour().doubleValue())),
                "ready",row.get("ready"),"assigned_to",row.get("assigned_actor_id")==null?null:row.get("assigned_actor_id").toString())).toList();
        if (tasks.isEmpty()) return v("status","INSUFFICIENT_DATA","reason","NO_OUTSTANDING_PICK_TASKS");
        var input=v("tasks",tasks,"pickers",pickers);
        var response=engine.run(scope,LABOR,input);
        if (response.body()==null) {
            results.observation(scope,LABOR.name(),"ENGINE_UNAVAILABLE",null,response.latencyMs(),v("tasks",tasks.size(),"pickers",pickers.size()));
            return v("status","ENGINE_UNAVAILABLE","reason",response.error());
        }
        String status=response.body().path("status").asString();
        if (!List.of("FEASIBLE","INFEASIBLE","PARTIAL").contains(status)) throw PredictionDataset.unavailable("Invalid optimization result.");
        var scenario=db.one("""
                INSERT INTO prediction.optimization_scenario(tenant_id,warehouse_id,wave_id,observed_at,parameters,actor_id,correlation_id)
                VALUES (:tenant_id,:warehouse_id,:wave,:observed,CAST(:input AS jsonb),:actor,:correlation) RETURNING id
                """,scope,v("wave",command.waveId(),"observed",calendar.observed(),"input",json.writeValueAsString(
                    v("tasks",tasks,"pickers",pickers,"waveRevision",wave.get("version"),"unitsPerHour",command.unitsPerHour())),
                    "actor",db.actor(),"correlation",db.correlation()),"Optimization scenario");
        long id=number(scenario,"id");
        db.execute("""
                INSERT INTO prediction.optimization_result(tenant_id,warehouse_id,scenario_id,model,model_revision,result)
                VALUES (:tenant_id,:warehouse_id,:id,'PICK_LOAD_BALANCE',1,CAST(:result AS jsonb))
                """,scope,v("id",id,"result",json.writeValueAsString(response.body())));
        results.observation(scope,LABOR.name(),status,null,response.latencyMs(),v("tasks",tasks.size(),"pickers",pickers.size()));
        db.audit("RECORD_OPTIMIZATION","prediction_optimization",scope,null,v("id",id,"status",status,"waveId",command.waveId()));
        return v("id",Long.toString(id),"status",status,"result",response.body(),"kind","REVIEW_ONLY");
    }

    Map<String,Object> laborOptions(Scope scope) {
        results.access(scope,WAVE_ESTIMATE);
        return v("pickers",db.rows(PICKERS_SQL+" ORDER BY id LIMIT 100",scope,Map.of()).stream().map(OpsDatabase::present).toList(),
                "zones",db.rows("SELECT id,code,name FROM facility.warehouse_zone WHERE warehouse_id=:warehouse_id ORDER BY id LIMIT 100",
                        scope,Map.of()).stream().map(OpsDatabase::present).toList());
    }

    @Transactional(timeout=6)
    public Map<String,Object> scenario(Scope scope,long id) {
        results.access(scope,WAVE_ESTIMATE);
        datasets.require(scope,"inventory.read");
        var row=present(db.one("""
                SELECT s.id,s.wave_id,s.observed_at,s.parameters::text AS parameters,r.model,r.model_revision,r.result::text AS result
                FROM prediction.optimization_scenario s JOIN prediction.optimization_result r
                  ON (r.tenant_id,r.warehouse_id,r.scenario_id)=(s.tenant_id,s.warehouse_id,s.id)
                WHERE s.tenant_id=:tenant_id AND s.warehouse_id=:warehouse_id AND s.id=:id
                """,scope,v("id",id),"Optimization scenario"));
        row.put("parameters",json.readTree((String)row.get("parameters")));
        var result=json.readTree((String)row.get("result"));
        row.put("result",result);
        for (var name:List.of("status","makespan_minutes","baseline_makespan_minutes","labor_hours")) row.put(name,result.path(name));
        db.audit("READ_RECOMMENDATION","prediction_optimization",scope,null,v("id",id));
        return row;
    }

    @Transactional(timeout=6)
    public Map<String,Object> scenarios(Scope scope) {
        results.access(scope,WAVE_ESTIMATE);
        var rows=db.rows("""
                SELECT s.id,s.wave_id,s.observed_at,r.model,r.result->>'status' AS status,
                       r.result->>'makespan_minutes' AS makespan_minutes,
                       r.result->>'baseline_makespan_minutes' AS baseline_makespan_minutes,
                       r.result->>'labor_hours' AS labor_hours
                FROM prediction.optimization_scenario s JOIN prediction.optimization_result r
                  ON (s.tenant_id,s.warehouse_id,s.id)=(r.tenant_id,r.warehouse_id,r.scenario_id)
                WHERE s.tenant_id=:tenant_id AND s.warehouse_id=:warehouse_id ORDER BY s.id DESC LIMIT 10
                """,scope,Map.of()).stream().map(OpsDatabase::present).toList();
        for (var row:rows) db.audit("READ_RECOMMENDATION","prediction_optimization",scope,null,v("id",Long.parseLong(row.get("id").toString())));
        return v("items",rows);
    }

    private Map<String,Object> persist(Scope scope,PredictiveResults.Metric metric,PredictionGateway.Operation operation,String model,
            Long item,Long wave,Long shipment,Long candidate,OffsetDateTime observed,PredictionGateway.Result gateway,JsonNode result,
            Map<String,Object> features,Map<String,Object> provenance) {
        var status=result==null?"ENGINE_UNAVAILABLE":result.path("status").asString();
        if (result==null) {
            results.observation(scope,operation.name(),status,null,gateway.latencyMs(),features);
            return v("status",status,"reason",gateway.error());
        }
        if (!List.of("READY","INSUFFICIENT_DATA","OBSERVED").contains(status)) throw PredictionDataset.unavailable("Invalid predictive response.");
        var saved=results.save(scope,metric,model,null,item,wave,shipment,candidate,observed,
                v("origin","OPERATIONAL","result",result,"features",features,"provenance",provenance));
        results.observation(scope,operation.name(),gateway.error()==null?status:"FALLBACK",
                Long.parseLong((String)saved.get("id")),gateway.latencyMs(),features);
        saved.put("status",status);
        return saved;
    }

    private static BigDecimal nullable(JsonNode measurement) {
        return measurement.isNumber()?measurement.decimalValue():null;
    }
    private static OffsetDateTime timestamp(Object value) {
        return ((java.sql.Timestamp)value).toInstant().atOffset(java.time.ZoneOffset.UTC);
    }
    private static Double minutes(OffsetDateTime start,OffsetDateTime end) {
        return end==null?null:Math.max(-525600,Math.min(525600,Duration.between(start,end).toSeconds()/60.0));
    }
}
