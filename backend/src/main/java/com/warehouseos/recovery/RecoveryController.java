package com.warehouseos.recovery;

import java.util.Map;

import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.CatalogPagination;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import static com.warehouseos.recovery.RecoveryStore.*;

@RestController
@Profile("local")
@RequestMapping("/api/v1/recovery/tenants/{tenant}/warehouses/{warehouse}")
class RecoveryController {
    private final RecoveryStore store;
    private final RecoveryExecution execution;
    private final RecoverySuggestions suggestions;

    RecoveryController(RecoveryStore store,RecoveryExecution execution,RecoverySuggestions suggestions) {
        this.store=store;
        this.execution=execution;
        this.suggestions=suggestions;
    }

    @GetMapping("/catalogue")
    public Object catalogue(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse) {
        return store.catalogue(store.scope(tenant,warehouse,READ));
    }

    @GetMapping("/summaries/requirements")
    public Object requirements(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse) {
        return Map.of("items",store.catalogue(store.scope(tenant,warehouse,READ)));
    }

    @GetMapping("/summaries/status/{id}")
    public Object status(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id) {
        return store.status(store.scope(tenant,warehouse,READ),id);
    }

    @PutMapping("/policies/{action}")
    public Object policy(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable RecoveryAction action,@RequestHeader(value=HttpHeaders.IF_MATCH,required=false) String revision,
            @RequestBody @Valid Policy policy) {
        return store.publishPolicy(store.scope(tenant,warehouse,POLICY),action,revision,policy);
    }

    @GetMapping("/candidates")
    public Object candidates(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestParam @Positive long incident,@RequestParam @Positive long investigation) {
        return store.candidates(store.scope(tenant,warehouse,CREATE),incident,investigation);
    }

    record InvestigationReference(@Positive long incidentId,@Positive long investigationId) implements ExactInput {}

    @PostMapping("/suggestions")
    public Object suggest(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestBody @Valid InvestigationReference reference) {
        return suggestions.suggest(store.scope(tenant,warehouse,CREATE),reference.incidentId(),reference.investigationId());
    }

    @GetMapping("/requests")
    public Object requests(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @Valid @ModelAttribute CatalogPagination page,@RequestParam(defaultValue="") @Size(max=24) String status,
            @RequestParam(required=false) @Positive Long incident) {
        return store.list(store.scope(tenant,warehouse,READ),page,status,incident);
    }

    @PostMapping("/requests")
    @ResponseStatus(HttpStatus.CREATED)
    public Object create(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@RequestBody @Valid Create create) {
        return store.create(store.scope(tenant,warehouse,CREATE),create);
    }

    @GetMapping("/requests/{id}")
    public ResponseEntity<Map<String,Object>> detail(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id) {
        var detail=store.detail(store.scope(tenant,warehouse,READ),id);
        var request=(Map<?,?>)detail.get("request");
        return ResponseEntity.ok().eTag(request.get("version").toString()).body(detail);
    }

    @PutMapping("/requests/{id}")
    public Object revise(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestHeader(value=HttpHeaders.IF_MATCH,required=false) String revision,@RequestBody @Valid Draft draft) {
        return store.revise(store.scope(tenant,warehouse,CREATE),id,revision,draft);
    }

    @PostMapping("/requests/{id}/decision")
    public Object decision(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestHeader(value=HttpHeaders.IF_MATCH,required=false) String revision,@RequestBody @Valid Review review) {
        String permission=switch (review.decision()) {
            case SUBMIT -> CREATE;
            case APPROVE -> APPROVE;
            case REJECT,REQUEST_REVISION -> REJECT;
            case CANCEL,REVOKE -> CANCEL;
            case EXPIRE -> VERIFY;
        };
        return store.review(store.scope(tenant,warehouse,permission),id,revision,review);
    }

    @PostMapping("/requests/{id}/execute")
    public Object execute(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestBody @Valid RecoveryExecution.Command command) {
        var scope=store.scope(tenant,warehouse,EXECUTE);
        var claim=execution.claim(scope,id,command);
        if (claim.result()!=null) {
            if ("APPROVAL_EXPIRED".equals(claim.result().get("code"))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,"The approval has expired.");
            }
            return claim.result();
        }
        try {
            return execution.execute(scope,id,command,claim.id());
        } catch (ResponseStatusException | AccessDeniedException | CatalogNotFound rejected) {
            execution.recordFailure(scope,id,claim.id(),true,"PRECONDITION_OR_DOMAIN_REJECTED");
            throw rejected;
        } catch (RuntimeException uncertain) {
            execution.recordFailure(scope,id,claim.id(),false,"OUTCOME_REQUIRES_RECONCILIATION");
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Reconcile the recovery outcome before starting another attempt.");
        }
    }

    @PostMapping("/requests/{id}/verify")
    public Object verify(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id) {
        return execution.verify(store.scope(tenant,warehouse,VERIFY),id);
    }

    @PostMapping("/requests/{id}/reconcile")
    public Object reconcile(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id) {
        return execution.reconcile(store.scope(tenant,warehouse,VERIFY),id);
    }

    @GetMapping("/requests/{id}/audit")
    public Object audit(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id) {
        return store.audit(store.scope(tenant,warehouse,AUDIT),id);
    }
}
