package com.warehouseos.operations;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import static com.warehouseos.inbound.OpsDatabase.*;

@RestController
@Profile("local")
@RequestMapping("/api/v1/integration/tenants/{tenant}/warehouses/{warehouse}")
class IntegrationController {
    private final IntegrationConfiguration config;
    private final IntegrationServiceAccounts identities;
    private final InboundMailbox mailbox;
    private final IntegrationRecovery recovery;

    IntegrationController(IntegrationConfiguration config,IntegrationServiceAccounts identities,InboundMailbox mailbox,IntegrationRecovery recovery) {
        this.config=config;this.identities=identities;this.mailbox=mailbox;this.recovery=recovery;
    }

    @PostMapping("/service-accounts")
    Map<String,Object> provision(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestBody @Valid IntegrationServiceAccounts.Registration input) { return identities.provision(tenant,warehouse,input); }

    @PostMapping("/systems")
    Map<String,Object> system(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestBody @Valid IntegrationConfiguration.SystemDefinition input) { return config.system(tenant,warehouse,input); }

    @PostMapping("/endpoints")
    Map<String,Object> endpoint(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestBody @Valid IntegrationConfiguration.Endpoint input) { return config.endpoint(tenant,warehouse,input); }

    @PutMapping("/transformations")
    Map<String,Object> mapping(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(value="If-Match",required=false) String expected,
            @RequestBody @Valid IntegrationConfiguration.Mapping input) { return config.mapping(tenant,warehouse,expected,input); }

    @PutMapping("/interfaces")
    Map<String,Object> definition(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestHeader(value="If-Match",required=false) String expected,
            @RequestBody @Valid IntegrationConfiguration.Interface input) { return config.definition(tenant,warehouse,expected,input); }

    @PostMapping("/subscriptions")
    Map<String,Object> subscription(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @RequestBody @Valid IntegrationConfiguration.Subscription input) { return config.subscribe(tenant,warehouse,input); }

    @PostMapping("/{resource:systems|endpoints|subscriptions}/{id}/{action:enable|disable}")
    Map<String,Object> enabled(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @PathVariable String resource,@PathVariable String action,@RequestHeader(value="If-Match",required=false) String expected,
            @RequestBody @Valid JobCatalog.Reason input) {
        return config.changeState(tenant,warehouse,resource,id,expected,"enable".equals(action),input);
    }

    @PostMapping(path="/interfaces/{id}/receive",consumes={MediaType.APPLICATION_JSON_VALUE,"text/csv"})
    Map<String,Object> receive(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @RequestHeader("X-External-Message-ID") @Pattern(regexp="[A-Za-z0-9._:-]{1,120}") String messageId,
            @RequestHeader("X-Payload-Schema-Version") @Positive int schema,HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong()>OperationsHttp.LIMIT) throw invalid("The integration payload exceeds 512 KiB.");
        byte[] payload=request.getInputStream().readNBytes(OperationsHttp.LIMIT+1);
        if (payload.length==0 || payload.length>OperationsHttp.LIMIT) throw invalid("Send a nonempty payload of up to 512 KiB.");
        String body;
        try {
            body=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(payload)).toString();
        } catch (java.nio.charset.CharacterCodingException badEncoding) {
            throw invalid("Send a UTF-8 integration payload.");
        }
        String media=MediaType.parseMediaType(request.getContentType()).isCompatibleWith(MediaType.APPLICATION_JSON)
                ?"application/json":"text/csv";
        var accepted=mailbox.receive(tenant,warehouse,id,messageId,schema,media,body);
        if (accepted.conflict()) throw conflict("The external message identifier already identifies another payload.");
        return accepted.message();
    }

    @PostMapping("/{resource:inbound|deliveries}/{id}/replay")
    Map<String,Object> replay(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,@PathVariable @Positive long id,
            @PathVariable String resource,@RequestHeader(value="If-Match",required=false) String expected,
            @RequestBody @Valid JobCatalog.Reason input) {
        return recovery.replay(tenant,warehouse,id,expected,"deliveries".equals(resource),input);
    }
}
