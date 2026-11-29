package com.warehouseos.prediction;

import java.util.Map;

import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import static com.warehouseos.prediction.PredictionDataset.*;

@RestController
@Profile("local")
@RequestMapping("/api/v1/prediction/tenants/{tenant}/warehouses/{warehouse}")
class PredictionController {
    private final PredictionDataset datasets;
    private final PredictiveModels models;
    private final PredictiveResults results;
    private final ControlTowerOperations operations;
    private final PredictiveEvidence evidence;
    private final OpsDatabase db;

    PredictionController(PredictionDataset datasets,PredictiveModels models,PredictiveResults results,
                         ControlTowerOperations operations,PredictiveEvidence evidence,OpsDatabase db) {
        this.datasets=datasets;this.models=models;this.results=results;this.operations=operations;this.evidence=evidence;this.db=db;
    }

    @GetMapping("/datasets")
    public Object datasets(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @Valid @ModelAttribute CatalogPagination page) {
        return datasets.list(datasets.scope(tenant,warehouse,READ),page);
    }

    @GetMapping("/datasets/{id}")
    public Object dataset(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id) {
        return datasets.details(datasets.scope(tenant,warehouse,READ),id);
    }

    @PostMapping("/datasets")
    @ResponseStatus(HttpStatus.CREATED)
    public Object capture(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@RequestBody @Valid Capture input) {
        var scope=datasets.scope(tenant,warehouse,DATASET);
        return input.origin()==Origin.SYNTHETIC?datasets.saveSynthetic(scope,input,datasets.generate(scope,input)):
                datasets.captureOperational(scope,input);
    }

    @PostMapping("/datasets/{id}/forecast")
    public Object forecast(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestBody @Valid PredictiveModels.Demand input) {
        return models.forecast(datasets.scope(tenant,warehouse,RUN),id,input);
    }

    @PostMapping("/datasets/{id}/train-wave")
    public Object train(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id) {
        return models.trainWave(datasets.scope(tenant,warehouse,RUN),id);
    }

    @GetMapping("/datasets/{id}/runs")
    public Object runs(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id) {
        return results.runs(datasets.scope(tenant,warehouse,READ),id);
    }

    @GetMapping("/runs/{id}")
    public Object run(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id) {
        return results.runDetails(datasets.scope(tenant,warehouse,READ),id);
    }

    @GetMapping("/models")
    public Object models(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse) {
        return models.models(datasets.scope(tenant,warehouse,READ));
    }

    @GetMapping("/models/{id}")
    public Object model(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id) {
        return models.model(datasets.scope(tenant,warehouse,READ),id);
    }

    @GetMapping("/model-catalog")
    public Object catalogue(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse) {
        var scope=datasets.scope(tenant,warehouse,READ);
        return db.rows("""
                SELECT r.code,r.family,r.description,v.revision,v.feature_revision FROM prediction.model_registry r
                  JOIN prediction.model_version v ON r.code=v.code ORDER BY r.family,r.code,v.revision
                """,scope,Map.of());
    }

    @PostMapping("/models/{id}/decision")
    public Object modelDecision(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestHeader(value=HttpHeaders.IF_MATCH,required=false) String revision,@RequestBody @Valid PredictiveModels.Decision decision) {
        return models.decide(datasets.scope(tenant,warehouse,MANAGE),id,revision,decision);
    }

    @PostMapping("/inventory")
    public Object inventory(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestBody @Valid ControlTowerOperations.Inventory input) {
        return operations.inventory(datasets.scope(tenant,warehouse,RUN),input);
    }

    @PostMapping("/waves/{id}")
    public Object wave(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestBody @Valid ControlTowerOperations.Capacity input) {
        return operations.wave(datasets.scope(tenant,warehouse,RUN),id,input);
    }

    @PostMapping("/shipments/{id}")
    public Object shipment(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestBody @Valid ControlTowerOperations.Capacity input) {
        return operations.shipment(datasets.scope(tenant,warehouse,RUN),id,input);
    }

    @PostMapping("/anomalies")
    public Object anomalies(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestParam(defaultValue="28") @Min(7) @Max(90) int days) {
        return operations.monitor(datasets.scope(tenant,warehouse,RUN),days);
    }

    @GetMapping("/labor-options")
    public Object laborOptions(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse) {
        return operations.laborOptions(datasets.scope(tenant,warehouse,READ));
    }

    @PostMapping("/scenarios")
    public Object labor(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestBody @Valid ControlTowerOperations.Labor input) {
        return operations.labor(datasets.scope(tenant,warehouse,RUN),input);
    }

    @GetMapping("/scenarios/{id}")
    public Object scenario(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id) {
        return operations.scenario(datasets.scope(tenant,warehouse,READ),id);
    }

    @GetMapping("/scenarios")
    public Object scenarios(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse) {
        return operations.scenarios(datasets.scope(tenant,warehouse,READ));
    }

    @GetMapping("/results")
    @Transactional(timeout=8)
    public Object results(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @Valid @ModelAttribute CatalogPagination page,@RequestParam(required=false) PredictiveResults.Metric metric) {
        return results.list(datasets.scope(tenant,warehouse,READ),page,metric);
    }

    @GetMapping("/results/{id}")
    public Object result(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id) {
        return results.details(datasets.scope(tenant,warehouse,READ),id);
    }

    @PostMapping("/results/{id}/feedback")
    public Object feedback(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestBody @Valid PredictiveResults.Feedback input) {
        return results.feedback(datasets.scope(tenant,warehouse,FEEDBACK),id,input);
    }

    @PostMapping("/results/{id}/explain")
    public Object explain(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id) {
        return evidence.explain(datasets.scope(tenant,warehouse,RUN),id);
    }

    @PostMapping("/results/{id}/incident")
    @ResponseStatus(HttpStatus.CREATED)
    public Object incident(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id) {
        return evidence.incident(datasets.scope(tenant,warehouse,READ),id);
    }

    @GetMapping("/monitoring")
    public Object monitoring(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse) {
        return evidence.monitoring(datasets.scope(tenant,warehouse,READ));
    }

    @GetMapping("/limitations")
    public Object limitations(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse) {
        datasets.scope(tenant,warehouse,READ);
        return evidence.limits();
    }

    enum Summary {
        FORECASTS(PredictiveResults.Metric.DAILY_FORECAST), INVENTORY(PredictiveResults.Metric.INVENTORY_RISK),
        WAVES(PredictiveResults.Metric.WAVE_ESTIMATE), SHIPPING(PredictiveResults.Metric.SHIPMENT_RISK),
        ANOMALIES(PredictiveResults.Metric.SYSTEM_ANOMALIES);
        final PredictiveResults.Metric metric;
        Summary(PredictiveResults.Metric metric) { this.metric=metric; }
    }

    @GetMapping("/summaries/{kind}")
    @Transactional(timeout=8)
    public Object summaries(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable Summary kind,
            @Valid @ModelAttribute CatalogPagination page) {
        return results.list(datasets.scope(tenant,warehouse,READ),page,kind.metric);
    }

    @GetMapping("/summaries/{kind}/{id}")
    public Object summary(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable Summary kind,
            @PathVariable @Positive long id) {
        Scope scope=datasets.scope(tenant,warehouse,READ);
        var row=results.details(scope,id);
        if (!kind.metric.name().equals(row.get("metric"))) throw new com.warehouseos.foundation.CatalogNotFound("Prediction of this kind");
        return results.summary(row);
    }
}
