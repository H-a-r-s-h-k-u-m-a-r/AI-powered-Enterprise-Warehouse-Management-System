package com.warehouseos.support;

import java.util.List;
import java.util.Map;

import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import static com.warehouseos.support.IncidentStore.*;

@RestController
@Profile("local")
@RequestMapping("/api/v1/support/tenants/{tenant}/warehouses/{warehouse}")
class IncidentController {
    private final IncidentStore incidents;
    private final InvestigationStore investigations;
    private final IncidentWorkflow workflow;
    private final SupportKnowledge knowledge;
    private final IncidentClassification classification;

    IncidentController(IncidentStore incidents, InvestigationStore investigations, IncidentWorkflow workflow, SupportKnowledge knowledge,
                       IncidentClassification classification) {
        this.incidents = incidents;
        this.investigations = investigations;
        this.workflow = workflow;
        this.knowledge = knowledge;
        this.classification = classification;
    }

    record Advance(@Min(1) @Max(8) int sequence, boolean useModel) {}
    record Symptoms(@NotBlank @Size(max=1500) String symptoms) {}

    @PostMapping("/classification")
    Map<String,Object> classify(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @Valid @RequestBody Symptoms input) {
        return classification.classify(incidents.scope(tenant, warehouse, CREATE),input.symptoms());
    }

    @GetMapping("/categories")
    List<Map<String, Object>> categories(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse) {
        return incidents.categories(incidents.scope(tenant, warehouse, READ));
    }

    @GetMapping("/assignees")
    List<Map<String, Object>> assignees(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse) {
        return incidents.assignees(incidents.scope(tenant, warehouse, ASSIGN));
    }

    @GetMapping("/incidents")
    ResultPage<Map<String, Object>> list(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @ModelAttribute CatalogPagination pagination, @RequestParam(defaultValue="") @Size(max=24) String category,
            @RequestParam(defaultValue="") @Size(max=24) String status, @RequestParam(defaultValue="") @Size(max=100) String q) {
        return incidents.list(incidents.scope(tenant, warehouse, READ), pagination, category, status, q);
    }

    @PostMapping("/incidents")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String,Object> create(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody IncidentStore.Draft request) {
        return incidents.create(incidents.scope(tenant, warehouse, CREATE), request);
    }

    @GetMapping("/incidents/{id}")
    Map<String,Object> detail(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id) {
        return incidents.detail(incidents.scope(tenant, warehouse, READ), id);
    }

    @GetMapping("/incidents/{id}/timeline")
    List<Map<String,Object>> timeline(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestParam(defaultValue="0") @Min(0) long after) {
        return incidents.timeline(incidents.scope(tenant, warehouse, READ), id, after);
    }

    @PostMapping("/incidents/{id}/comments")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void comment(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @Valid @RequestBody IncidentStore.Comment comment) {
        incidents.comment(incidents.scope(tenant, warehouse, CREATE), id, comment);
    }

    @PutMapping("/incidents/{id}/triage")
    Map<String,Object> triage(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(name="If-Match",required=false) String version,
            @Valid @RequestBody IncidentStore.Triage triage) {
        return incidents.triage(incidents.scope(tenant, warehouse, ASSIGN), id, version, triage);
    }

    @PostMapping("/incidents/{id}/status")
    Map<String,Object> status(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(name="If-Match",required=false) String version,
            @Valid @RequestBody IncidentStore.Change change) {
        String permission = switch (change.action()) {
            case ESCALATE -> ASSIGN;
            case RECORD_MANUAL_RESOLUTION -> REVIEW;
            case REOPEN, CLOSE -> CLOSE;
        };
        return incidents.change(incidents.scope(tenant, warehouse, permission), id, version, change);
    }

    @GetMapping("/incidents/{id}/investigations")
    List<Map<String,Object>> history(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id) {
        return investigations.history(incidents.scope(tenant, warehouse, READ), id);
    }

    @PostMapping("/incidents/{id}/investigations")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String,Object> start(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @RequestParam(defaultValue="false") boolean verify, @RequestHeader(name="If-Match",required=false) String version) {
        return investigations.start(incidents.scope(tenant, warehouse, verify ? VERIFY : INVESTIGATE), id, version, verify);
    }

    @GetMapping("/incidents/{id}/investigations/{run}")
    Map<String,Object> plan(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @PathVariable @Positive long run) {
        return investigations.detail(incidents.scope(tenant, warehouse, READ), id, run);
    }

    @GetMapping("/incidents/{id}/investigations/{run}/evidence")
    Map<String,Object> evidence(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @PathVariable @Positive long run) {
        return investigations.evidence(incidents.scope(tenant, warehouse, EVIDENCE), id, run);
    }

    @GetMapping("/incidents/{id}/findings")
    Map<String,Object> latestFindings(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id) {
        var scope = incidents.scope(tenant, warehouse, EVIDENCE);
        var latest = investigations.history(scope, id).stream().findFirst();
        return Map.of("items", latest.isEmpty() ? List.of() : investigations.evidence(scope,id,
                Long.parseLong((String) latest.get().get("id"))).get("assessments"));
    }

    @PostMapping("/incidents/{id}/investigations/{run}/advance")
    Map<String,Object> advance(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @PathVariable @Positive long run, @Valid @RequestBody Advance command) {
        return workflow.advance(incidents.scope(tenant, warehouse, EVIDENCE), id, run, command.sequence(), command.useModel());
    }

    @PostMapping("/incidents/{id}/investigations/{run}/cancel")
    Map<String,Object> cancel(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse, @PathVariable @Positive long id,
            @PathVariable @Positive long run) {
        return investigations.cancel(incidents.scope(tenant, warehouse, EVIDENCE), id, run);
    }

    @GetMapping("/articles")
    List<Map<String,Object>> articles(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestParam(defaultValue="") @Size(max=24) String category, @RequestParam(defaultValue="") @Size(max=12) String kind,
            @RequestParam(defaultValue="") @Size(max=100) String q) {
        return knowledge.list(incidents.scope(tenant, warehouse, READ), category, kind, q);
    }

    @GetMapping("/articles/summaries")
    Map<String,Object> articleSummaries(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestParam(defaultValue="") @Size(max=12) String kind, @RequestParam(defaultValue="") @Size(max=100) String q) {
        return Map.of("items", knowledge.summaries(incidents.scope(tenant, warehouse, READ), kind, q));
    }

    @PutMapping("/articles/{code}")
    Map<String,Object> publish(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Pattern(regexp="[A-Z][A-Z0-9_-]{0,47}") String code, @RequestHeader(name="If-Match",required=false) String version,
            @Valid @RequestBody SupportKnowledge.Publication publication) {
        return knowledge.publish(incidents.scope(tenant, warehouse, READ), code, version, publication);
    }

    @DeleteMapping("/articles/{code}")
    Map<String,Object> retire(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Pattern(regexp="[A-Z][A-Z0-9_-]{0,47}") String code, @RequestHeader(name="If-Match",required=false) String version) {
        return knowledge.retire(incidents.scope(tenant, warehouse, READ), code, version);
    }

    @PostMapping("/incidents/{id}/investigations/{run}/feedback")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void feedback(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @PathVariable @Positive long run, @Valid @RequestBody SupportKnowledge.Feedback input) {
        var scope = incidents.scope(tenant, warehouse, EVIDENCE);
        investigations.detail(scope, id, run);
        knowledge.rate(scope, id, run, null, null, input);
    }

    @PostMapping("/articles/{code}/{revision}/feedback")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void articleFeedback(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Pattern(regexp="[A-Z][A-Z0-9_-]{0,47}") String code, @PathVariable @Positive int revision,
            @Valid @RequestBody SupportKnowledge.Feedback input) {
        knowledge.rate(incidents.scope(tenant, warehouse, READ), null, null, code, revision, input);
    }

    @PostMapping("/retention")
    Map<String,Long> retain(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse) {
        return Map.of("redacted", investigations.retain(incidents.scope(tenant, warehouse, REVIEW)));
    }
}
