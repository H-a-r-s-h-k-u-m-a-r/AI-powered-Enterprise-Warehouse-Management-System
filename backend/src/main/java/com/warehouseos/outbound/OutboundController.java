package com.warehouseos.outbound;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static com.warehouseos.inbound.OpsDatabase.match;

@RestController
@Profile("local")
@RequestMapping(OutboundController.ROOT)
class OutboundController {
    static final String ROOT = "/api/v1/outbound/tenants/{tenant}/warehouses/{warehouse}";
    record Batch(@NotBlank @Size(max=120) String controlReference, @NotEmpty @Size(max=300) List<JsonNode> orders) {}

    private final OutboundOrders orders;
    private final OutboundRead reads;
    private final OutboundImport imports;
    private final ObjectMapper json;

    OutboundController(OutboundOrders orders,OutboundRead reads,OutboundImport imports,ObjectMapper json) {
        this.orders = orders;
        this.reads = reads;
        this.imports = imports;
        this.json = json;
    }

    @GetMapping("/{resource}")
    ResultPage<Map<String,Object>> list(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable String resource,@Valid @ModelAttribute CatalogPagination page,@Valid @ModelAttribute OutboundRead.Filters filters) {
        return reads.list(tenant,warehouse,resource,page.toPageRequest(),filters);
    }

    @GetMapping("/{resource}/{id}")
    ResponseEntity<Map<String,Object>> detail(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable String resource,@PathVariable @Positive long id) {
        return response(reads.detail(tenant,warehouse,resource,id));
    }

    @PostMapping("/orders")
    JsonNode manual(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody OutboundOrderInput input) {
        return orders.create(tenant,warehouse,"MANUAL",key,input);
    }

    @PostMapping("/orders/external/{source}")
    JsonNode single(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable String source,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody OutboundOrderInput input) {
        return orders.create(tenant,warehouse,OutboundOrders.source(source),key,input);
    }

    @PutMapping("/orders/{id}")
    ResponseEntity<Map<String,Object>> amend(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody OutboundOrderInput.Header input) {
        return response(orders.amend(tenant,warehouse,id,version,input));
    }

    @PostMapping("/orders/{id}/validate")
    ResponseEntity<Map<String,Object>> validate(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version) {
        return response(orders.validate(tenant,warehouse,id,version));
    }

    @PostMapping("/imports/{source}/json")
    Map<String,Object> batch(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable String source,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody Batch input) {
        return importBatch(tenant,warehouse,source,key,input.controlReference(),"JSON",input.orders());
    }

    @PostMapping(path="/imports/{source}/csv",consumes="text/csv")
    Map<String,Object> csv(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable String source,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@RequestParam @NotBlank @Size(max=120) String controlReference,
            HttpServletRequest request) throws IOException {
        return importBatch(tenant,warehouse,source,key,controlReference,"CSV",OutboundCsv.read(request.getReader(),json));
    }

    @PostMapping("/import-records/{id}/retry")
    ResponseEntity<Map<String,Object>> retry(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(value="If-Match",required=false) String version) {
        if (version==null) match(version,0);
        return response(imports.process(tenant,warehouse,id,version));
    }

    private Map<String,Object> importBatch(long tenant,long warehouse,String source,String key,String control,String format,List<JsonNode> payload) {
        long batch = imports.start(tenant,warehouse,OutboundOrders.source(source),control,format,key,payload);
        for (long record : imports.pending(tenant,warehouse,batch)) imports.process(tenant,warehouse,record,null);
        return imports.summary(tenant,warehouse,batch);
    }

    static ResponseEntity<Map<String,Object>> response(Map<String,Object> result) {
        var response = ResponseEntity.ok();
        if (result.get("version")!=null) response.eTag(String.valueOf(result.get("version")));
        return response.body(result);
    }
}
