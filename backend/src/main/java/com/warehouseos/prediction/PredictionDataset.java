package com.warehouseos.prediction;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.warehouseos.copilot.PredictionGateway;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.copilot.PredictionGateway.Operation.SYNTHETIC;

@Service
@Profile("local")
class PredictionDataset {
    enum Origin { OPERATIONAL,SYNTHETIC }
    enum Series { ITEM_DEMAND,ORDER_VOLUME,OPERATIONS }
    record Capture(@NotNull Origin origin,@NotNull Series series,@NotNull LocalDate firstDate,@NotNull LocalDate lastDate,
                   @Positive Long itemId,@PositiveOrZero Integer seed) {}
    record Calendar(ZoneId zone,long revision,OffsetDateTime observed) {
        LocalDate today() { return observed.toInstant().atZone(zone).toLocalDate(); }
    }
    record Feature(LocalDate date,JsonNode features) {}
    record Collection(Calendar calendar,List<Feature> rows,Map<String,Object> provenance) {}

    static final String SCOPE=" WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id ";
    static final String READ="prediction.read", DATASET="prediction.dataset", RUN="prediction.run",
            FEEDBACK="prediction.feedback", MANAGE="prediction.model.manage";
    private static final List<String> OPERATIONS=List.of("outbound.read","inbound.read","inventory.read","wave.read",
            "execution.read","shipping.read","console.read","integration.read");

    private final OpsDatabase db;
    private final PredictionGateway engine;
    private final ObjectMapper json;

    PredictionDataset(OpsDatabase db,PredictionGateway engine,ObjectMapper json) {
        this.db=db;
        this.engine=engine;
        this.json=json;
    }

    Scope scope(long tenant,long warehouse,String permission) {
        var scope=db.scope(tenant,warehouse,READ);
        if (!READ.equals(permission)) require(scope,permission);
        return scope;
    }

    void require(Scope scope,String permission) {
        db.scope(scope.tenantId(),scope.warehouseId(),permission);
    }

    void access(Scope scope,Origin origin,Series series) {
        if (origin==Origin.SYNTHETIC) return;
        if (series==Series.OPERATIONS) OPERATIONS.forEach(permission->require(scope,permission));
        else require(scope,"outbound.read");
    }

    Calendar calendar(Scope scope) {
        var row=db.one("""
                SELECT COALESCE(p.time_zone,'UTC') AS zone,COALESCE(p.revision,0) AS revision,
                       statement_timestamp() AS observation
                  FROM (SELECT 1) seed LEFT JOIN config.outbound_policy_effective p
                    ON p.tenant_id=:tenant_id AND p.warehouse_id=:warehouse_id
                """,scope,Map.of(),"Prediction calendar");
        return new Calendar(ZoneId.of((String)row.get("zone")),number(row,"revision"),
                ((java.sql.Timestamp)row.get("observation")).toInstant().atOffset(java.time.ZoneOffset.UTC));
    }

    @Transactional(isolation=Isolation.REPEATABLE_READ,timeout=15)
    public Map<String,Object> captureOperational(Scope scope,Capture input) {
        var calendar=calendar(scope);
        validate(scope,input,calendar);
        var rows=input.series()==Series.OPERATIONS?operationFeatures(scope,input.firstDate(),input.lastDate(),calendar)
                :demand(scope,input,calendar);
        var provenance=input.series()==Series.OPERATIONS
                ?v("sources",List.of("event.outbox_event","inventory.stock_snapshot","scheduler.job_attempt",
                        "scheduler.job_execution","integration.message_attempt","event.delivery_attempt","event.outbox_delivery",
                        "wave.wave_release","wave.allocation_result","task.task_status_history"),
                        "coverage","Null measurements precede observed source coverage. Some operational series are sparse.")
                :v("sources",List.of("event.outbox_event","audit.entity_change"),
                        "measure",input.series()==Series.ITEM_DEMAND?"Original ordered base units on CREATE":"Original orders authored",
                        "coverage","Absent days after the first scoped order can be zero. A day of partial initial coverage is omitted.");
        return save(scope,input,new Collection(calendar,rows,provenance));
    }

    Collection generate(Scope scope,Capture input) {
        var calendar=calendar(scope);
        validate(scope,input,calendar);
        var rows=new ArrayList<Feature>();
        long deadline=System.nanoTime()+Duration.ofSeconds(18).toNanos();
        for (LocalDate first=input.firstDate();!first.isAfter(input.lastDate());first=first.plusDays(24)) {
            int days=(int)Math.min(24,input.lastDate().toEpochDay()-first.toEpochDay()+1);
            if (System.nanoTime()>deadline) throw unavailable("The synthetic engine exceeded its job deadline.");
            var result=engine.run(scope,SYNTHETIC,v("first_date",first,"days",days,"seed",input.seed()));
            if (result.body()==null || result.body().path("revision").asInt()!=1 || result.body().path("rows").size()!=days) {
                throw unavailable("The synthetic dataset engine is unavailable.");
            }
            int index=0;
            for (var point:result.body().path("rows")) {
                var date=first.plusDays(index++);
                if (!point.isObject() || !date.toString().equals(point.path("date").asString())) {
                    throw unavailable("The synthetic dataset did not match the requested dates.");
                }
                rows.add(new Feature(date,point));
            }
        }
        return new Collection(calendar,List.copyOf(rows),v("sources",List.of("LOCAL_SYNTHETIC_GENERATOR_V1"),"seed",input.seed(),
                "population",rows.size(),"assumptions",List.of("Lower weekend demand","November and December peak",
                "Intermittent congestion and shortages","Independent per-date seeds","Three synthetic wave observations per date")));
    }

    @Transactional(timeout=12)
    public Map<String,Object> saveSynthetic(Scope scope,Capture input,Collection data) {
        validate(scope,input,data.calendar());
        return save(scope,input,data);
    }

    private void validate(Scope scope,Capture input,Calendar calendar) {
        access(scope,input.origin(),input.series());
        if (input.firstDate().isBefore(LocalDate.of(2000,1,1)) || input.lastDate().isBefore(input.firstDate())
                || input.lastDate().toEpochDay()-input.firstDate().toEpochDay()>365
                || !input.lastDate().isBefore(calendar.today())) throw invalid("Choose up to 366 closed warehouse business dates.");
        if ((input.seed()!=null)!=(input.origin()==Origin.SYNTHETIC)) throw invalid("Supply a seed only for synthetic history.");
        boolean item=input.origin()==Origin.OPERATIONAL && input.series()==Series.ITEM_DEMAND;
        if (item!=(input.itemId()!=null)) throw invalid("Supply an item only for operational item demand.");
        if (item) item(scope,input.itemId());
    }

    Map<String,Object> item(Scope scope,long item) {
        return db.one("""
                SELECT i.id,i.base_uom,w.min_quantity,w.created_at,w.version
                  FROM master.item_warehouse w JOIN master.item_master i ON (i.tenant_id,i.id)=(w.tenant_id,w.item_id)
                 WHERE w.tenant_id=:tenant_id AND w.warehouse_id=:warehouse_id AND w.item_id=:item
                   AND w.status='ACTIVE' AND i.status='ACTIVE'
                """,scope,v("item",item),"Active item in warehouse");
    }

    private Map<String,Object> save(Scope scope,Capture input,Collection collection) {
        ensureWarehouse(scope);
        var calendar=collection.calendar();
        var digest=db.fingerprint(v("origin",input.origin(),"series",input.series(),"item",input.itemId(),"zone",calendar.zone().getId(),
                "seed",input.seed(),"first",input.firstDate(),"last",input.lastDate(),"provenance",collection.provenance(),"features",collection.rows()));
        var row=db.one("""
                INSERT INTO prediction.dataset(tenant_id,warehouse_id,origin,series,item_id,seed,first_date,last_date,time_zone,
                    policy_revision,observed_at,feature_revision,fingerprint,provenance,actor_id,correlation_id)
                VALUES (:tenant_id,:warehouse_id,:origin,:series,:item,:seed,:first,:last,:zone,
                    :policy,:observed,1,:fingerprint,CAST(:provenance AS jsonb),:actor,:correlation)
                RETURNING id,origin,series,item_id,seed,first_date,last_date,time_zone,observed_at,fingerprint,revision,feature_revision
                """,scope,v("origin",input.origin().name(),"series",input.series().name(),"item",input.itemId(),"seed",input.seed(),
                "first",input.firstDate(),"last",input.lastDate(),"zone",calendar.zone().getId(),"policy",calendar.revision(),
                "observed",calendar.observed(),"fingerprint",digest,"provenance",json.writeValueAsString(collection.provenance()),
                "actor",db.actor(),"correlation",db.correlation()),"Dataset");
        var args=v("id",row.get("id"),"rows",json.writeValueAsString(collection.rows()));
        db.execute("""
                INSERT INTO prediction.feature_snapshot(tenant_id,warehouse_id,dataset_id,business_date,features)
                SELECT :tenant_id,:warehouse_id,:id,x.date,x.features
                  FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS x(date date,features jsonb)
                """,scope,args);
        db.audit("CREATE_DATASET","prediction_dataset",scope,null,v("id",row.get("id"),"origin",row.get("origin"),
                "series",row.get("series"),"fingerprint",digest,"rows",collection.rows().size()));
        return present(row);
    }

    void ensureWarehouse(Scope scope) {
        db.execute("""
                INSERT INTO workbench.warehouse_scope(tenant_id,warehouse_id,company_id)
                VALUES (:tenant_id,:warehouse_id,:company) ON CONFLICT (tenant_id,warehouse_id) DO NOTHING
                """,scope,v("company",scope.companyId()));
    }

    Map<String,Object> load(Scope scope,long id) {
        var row=db.one("SELECT *,provenance::text AS provenance_json FROM prediction.dataset"+SCOPE+" AND id=:id",
                scope,v("id",id),"Dataset");
        access(scope,Origin.valueOf((String)row.get("origin")),Series.valueOf((String)row.get("series")));
        return row;
    }

    List<Feature> features(Scope scope,long dataset) {
        return db.rows("SELECT business_date,features::text AS snapshot FROM prediction.feature_snapshot"+SCOPE+
                " AND dataset_id=:id ORDER BY business_date",scope,v("id",dataset)).stream().map(row->new Feature(
                ((java.sql.Date)row.get("business_date")).toLocalDate(),json.readTree((String)row.get("snapshot")))).toList();
    }

    ResultPage<Map<String,Object>> list(Scope scope,CatalogPagination page) {
        var paging=page.toPageRequest();
        boolean order=db.can(scope,"outbound.read");
        boolean ops=OPERATIONS.stream().allMatch(permission->db.can(scope,permission));
        var args=v("limit",paging.getPageSize(),"offset",paging.getOffset(),"order",order,"ops",ops);
        String query=" FROM prediction.dataset"+SCOPE+" AND (origin='SYNTHETIC' OR (:ops AND series='OPERATIONS') OR (:order AND series<>'OPERATIONS')) ";
        return ResultPage.of(db.rows("SELECT id,origin,series,item_id,seed,first_date,last_date,time_zone,observed_at,fingerprint,revision"
                        +query+" ORDER BY id DESC LIMIT :limit OFFSET :offset",scope,args).stream().map(OpsDatabase::present).toList(),
                paging,db.count("SELECT count(*)"+query,scope,args));
    }

    Map<String,Object> details(Scope scope,long id) {
        var row=present(load(scope,id));
        row.remove("provenance");
        row.put("provenance",json.readTree((String)row.remove("provenance_json")));
        var features=features(scope,id);
        row.put("featureCount",features.size());
        row.put("recentFeatures",features.subList(Math.max(0,features.size()-7),features.size()));
        return row;
    }

    private List<Feature> demand(Scope scope,Capture input,Calendar calendar) {
        boolean item=input.itemId()!=null;
        String measure=item?"""
                SELECT orders.day,sum((change.after_values->>'ordered_quantity')::numeric) AS value FROM orders
                JOIN audit.audit_event audit ON (audit.tenant_id,audit.warehouse_id,audit.correlation_id)=
                    (:tenant_id,:warehouse_id,orders.correlation_id)
                 AND audit.entity_type='outbound_order_line' AND audit.action='CREATE'
                JOIN audit.entity_change change ON change.event_id=audit.id
                 AND change.after_values->>'order_id'=orders.aggregate_id::text
                 AND change.after_values->>'item_id'=CAST(:item AS text)
                GROUP BY orders.day
                """:"SELECT day,count(*) AS value FROM orders GROUP BY day";
        var params=v("first",input.firstDate(),"last",input.lastDate(),"zone",calendar.zone().getId(),"cutoff",calendar.observed(),"item",input.itemId(),
                "item_since",item?item(scope,input.itemId()).get("created_at"):null);
        var rows=db.rows("""
                WITH days AS (SELECT CAST(:first AS date)+number AS day FROM generate_series(0,CAST(:last AS date)-CAST(:first AS date)) number),
                coverage AS (
                   SELECT (min(created_at) AT TIME ZONE :zone)::date AS first
                     FROM event.outbox_event WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND event_type='outbound.order.created'
                       AND created_at<=:cutoff
                ), orders AS (
                   SELECT (created_at AT TIME ZONE :zone)::date AS day,aggregate_id,correlation_id FROM event.outbox_event
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND event_type='outbound.order.created'
                      AND created_at>=CAST(:first AS timestamp) AT TIME ZONE :zone
                      AND created_at<CAST(CAST(:last AS date)+1 AS timestamp) AT TIME ZONE :zone AND created_at<=:cutoff
                ), metric AS (
                """+measure+"""
                )
                SELECT days.day, CASE WHEN days.day>coverage.first
                   AND (CAST(:item_since AS timestamptz) IS NULL OR days.day>(CAST(:item_since AS timestamptz) AT TIME ZONE :zone)::date)
                   THEN COALESCE(metric.value,0) END AS value
                FROM days CROSS JOIN coverage LEFT JOIN metric USING(day) ORDER BY day
                """,scope,params);
        String key=item?"item_demand":"order_volume";
        return rows.stream().map(row->new Feature(((java.sql.Date)row.get("day")).toLocalDate(),
                json.valueToTree(v(key,row.get("value"))))).toList();
    }

    List<Feature> operations(Scope scope,LocalDate first,LocalDate last,Calendar calendar) {
        var args=v("first",first,"last",last,"zone",calendar.zone().getId(),"cutoff",calendar.observed());
        return db.rows(PredictiveHistory.OPERATIONS,scope,args).stream().map(row->new Feature(
                ((java.sql.Date)row.get("day")).toLocalDate(),json.readTree((String)row.get("features")))).toList();
    }

    private List<Feature> operationFeatures(Scope scope,LocalDate first,LocalDate last,Calendar calendar) {
        var examples=db.rows(PredictiveHistory.WAVES,scope,v("first",first,"last",last,"zone",calendar.zone().getId(),
                "cutoff",calendar.observed())).stream().collect(java.util.stream.Collectors.toMap(
                    row->((java.sql.Date)row.get("day")).toLocalDate(),row->json.readTree((String)row.get("examples"))));
        var rows=operations(scope,first,last,calendar);
        for (var row:rows) {
            ((tools.jackson.databind.node.ObjectNode)row.features()).set("wave_examples",
                    examples.getOrDefault(row.date(),json.createArrayNode()));
        }
        return rows;
    }

    static ResponseStatusException unavailable(String message) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,message);
    }
}
