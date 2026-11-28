package com.warehouseos.copilot;

import java.util.List;
import java.util.Map;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.inbound.OpsDatabase;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("local")
@RequestMapping("/api/v1/copilot/tenants/{tenant}/warehouses/{warehouse}")
class CopilotController {
    private static final String MATCH="If-Match";
    private final CopilotStore store;
    private final CopilotService service;
    private final KnowledgeCenter knowledge;
    private final OpsDatabase db;

    CopilotController(CopilotStore store,CopilotService service,KnowledgeCenter knowledge,OpsDatabase db) {
        this.store=store;this.service=service;this.knowledge=knowledge;this.db=db;
    }

    @GetMapping("/conversations")
    ResultPage<Map<String,Object>> conversations(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @Valid @ModelAttribute CatalogPagination page) {
        return store.conversations(tenant,warehouse,page);
    }
    @PostMapping("/conversations")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String,Object> create(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @Valid @RequestBody CopilotStore.Conversation body) {
        return store.create(tenant,warehouse,body);
    }
    @GetMapping("/conversations/{conversation}/messages")
    ResultPage<Map<String,Object>> history(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long conversation,@Valid @ModelAttribute CatalogPagination page) {
        return store.history(tenant,warehouse,conversation,page);
    }
    @PostMapping("/conversations/{conversation}/messages")
    CopilotContract.Reply send(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long conversation,@Valid @RequestBody CopilotStore.Input body) {
        return service.send(tenant,warehouse,conversation,body);
    }
    @DeleteMapping("/conversations/{conversation}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long conversation,@RequestHeader(name=MATCH,required=false) String expected) {
        store.delete(tenant,warehouse,conversation,expected);
    }
    @PostMapping("/conversations/{conversation}/requests/{request}/feedback")
    Map<String,Object> feedback(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long conversation,@PathVariable @Positive long request,@Valid @RequestBody CopilotStore.Feedback body) {
        return store.feedback(tenant,warehouse,conversation,request,body);
    }
    @GetMapping("/tools")
    List<Map<String,Object>> tools(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse) {
        return service.tools(tenant,warehouse);
    }
    @GetMapping("/model")
    Map<String,Object> model(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse) {
        return store.config(tenant,warehouse);
    }
    @PutMapping("/model")
    Map<String,Object> configure(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(name=MATCH,required=false) String expected,@Valid @RequestBody CopilotStore.Configuration body) {
        return store.configure(tenant,warehouse,expected,body);
    }
    @GetMapping("/audit")
    ResultPage<Map<String,Object>> audit(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @Valid @ModelAttribute CatalogPagination page) {
        return store.audit(tenant,warehouse,page);
    }
    @PostMapping("/retention")
    Map<String,Object> retain(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse) {
        return store.retain(tenant,warehouse);
    }
    @GetMapping("/knowledge/documents")
    ResultPage<Map<String,Object>> documents(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @Valid @ModelAttribute CatalogPagination page) {
        return knowledge.list(tenant,warehouse,page);
    }
    @PutMapping("/knowledge/documents")
    Map<String,Object> publish(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(name=MATCH,required=false) String expected,@Valid @RequestBody KnowledgeCenter.Publication body) {
        return knowledge.publish(tenant,warehouse,expected,body);
    }
    @DeleteMapping("/knowledge/documents/{id}")
    Map<String,Object> deactivate(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable @Positive long id,@RequestHeader(name=MATCH,required=false) String expected) {
        return knowledge.deactivate(tenant,warehouse,id,expected);
    }
    @GetMapping("/knowledge/search")
    List<KnowledgeCenter.Hit> search(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestParam @NotBlank @Size(max=80) String q) {
        return knowledge.retrieve(db.scope(tenant,warehouse,KnowledgeCenter.READ),q);
    }
}
