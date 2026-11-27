package com.warehouseos.wave;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("local")
@RequestMapping(WaveData.ROOT)
class WavePlanningController {
    private final WaveSettings settings;
    private final WaveMembership membership;
    private final WavePlanning plans;

    WavePlanningController(WaveSettings settings,WaveMembership membership,WavePlanning plans) {
        this.settings=settings; this.membership=membership; this.plans=plans;
    }

    @PutMapping("/strategies")
    ResponseEntity<Map<String,Object>> strategy(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(value="If-Match",required=false) String version,@Valid @RequestBody WaveSettings.Strategy input) {
        return response(settings.strategy(tenant,warehouse,version,input));
    }

    @PutMapping("/policies")
    ResponseEntity<Map<String,Object>> policy(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(value="If-Match",required=false) String version,@Valid @RequestBody WaveSettings.ReleasePolicy input) {
        return response(settings.policy(tenant,warehouse,version,input));
    }

    @PutMapping("/templates")
    ResponseEntity<Map<String,Object>> template(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(value="If-Match",required=false) String version,@Valid @RequestBody WaveSettings.Template input) {
        return response(settings.template(tenant,warehouse,version,input));
    }

    @PutMapping("/pick-locations/{id}")
    ResponseEntity<Map<String,Object>> location(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody WaveSettings.Location input) {
        return response(settings.location(tenant,warehouse,id,version,input));
    }

    @PostMapping("/waves")
    JsonNode create(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody WaveMembership.Create input) {
        return membership.create(tenant,warehouse,key,input);
    }

    @PutMapping("/waves/{id}")
    ResponseEntity<Map<String,Object>> configure(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody WaveMembership.Settings input) {
        return response(membership.configure(tenant,warehouse,id,version,input));
    }

    @PostMapping("/waves/{id}/demand")
    ResponseEntity<Map<String,Object>> add(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody WaveMembership.Selection input) {
        return response(membership.add(tenant,warehouse,id,version,input));
    }

    @DeleteMapping("/waves/{id}/demand/{demand}")
    ResponseEntity<Map<String,Object>> remove(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@PathVariable @Positive long demand,@RequestHeader(value="If-Match",required=false) String version) {
        return response(membership.remove(tenant,warehouse,id,demand,version));
    }

    @PostMapping("/waves/{id}/plan")
    ResponseEntity<Map<String,Object>> plan(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version) {
        return response(plans.plan(tenant,warehouse,id,version));
    }

    static ResponseEntity<Map<String,Object>> response(Map<String,Object> row) {
        var response=ResponseEntity.ok();
        Object revision=row.getOrDefault("version",row.get("revision"));
        if (revision!=null) response.eTag(revision.toString());
        return response.body(row);
    }
}
