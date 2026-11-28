package com.warehouseos.operations;

import java.io.IOException;
import java.util.Map;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class InboundProcessing {
    private final InboundMailbox mailbox;
    private final OperationsHttp http;
    private final ObjectMapper json;

    InboundProcessing(InboundMailbox mailbox,OperationsHttp http,ObjectMapper json) {
        this.mailbox=mailbox;this.http=http;this.json=json;
    }

    long run(JobHandlers.Work work,String onlyType,boolean retryOnly) throws InterruptedException {
        long processed=0;
        String token=null;
        for (int index=0;index<20;index++) {
            if (Thread.interrupted()) throw new InterruptedException();
            var claim=mailbox.claim(work.scope(),onlyType,retryOnly);
            if (claim==null) break;
            var result=InboundMailbox.Outcome.failure("SERVICE_IDENTITY_UNAVAILABLE",true);
            try {
                if (token==null) token=http.workerToken();
                result=process(claim,token);
            } catch (IOException unavailable) {
                result=InboundMailbox.Outcome.failure("BUSINESS_API_UNAVAILABLE",true);
            } catch (InterruptedException interrupted) {
                mailbox.finish(claim,InboundMailbox.Outcome.failure("PROCESSING_INTERRUPTED",true));
                throw interrupted;
            }
            mailbox.finish(claim,result);
            if (result.error()==null) processed++;
        }
        return processed;
    }

    private InboundMailbox.Outcome process(InboundMailbox.Claim claim,String token) throws IOException,InterruptedException {
        final JsonNode normalized;
        try {
            var original=IntegrationPayload.parse(json,claim.contentType(),claim.raw());
            normalized=IntegrationPayload.transform(json,original,claim.aliases());
        } catch (RuntimeException invalid) {
            return InboundMailbox.Outcome.failure("INVALID_TRANSFORMATION",false);
        }
        var scope=claim.scope();
        String key="integration-"+claim.id();
        String path,version=null;
        var payload=normalized.deepCopy();
        switch (claim.type()) {
            case "ITEM" -> {
                return item(scope,claim,payload,token,key);
            }
            case "PURCHASE_ORDER" -> path=path("inbound",scope)+"/purchase-orders/import";
            case "ASN" -> path=path("inbound",scope)+"/asns/import";
            case "OUTBOUND_ORDER" -> {
                if (!payload.path("externalReference").asString("").matches("[A-Za-z0-9._:-]{1,120}")) {
                    return InboundMailbox.Outcome.failure("MISSING_BUSINESS_REFERENCE",false);
                }
                path=path("outbound",scope)+"/orders/external/"+claim.source();
            }
            case "ORDER_CANCELLATION" -> {
                String orderId=payload.path("orderId").asString("");
                version=payload.path("version").asString("");
                if (!orderId.matches("[1-9][0-9]{0,17}") || !version.matches("[0-9]{1,17}")) {
                    return InboundMailbox.Outcome.failure("INVALID_ORDER_REVISION",false);
                }
                path=path("outbound",scope)+"/orders/"+orderId+"/cancel";
                var cancellation=json.createObjectNode();
                for (String field:new String[]{"reasonCodeId","notes","lineId","quantity"}) {
                    if (payload.has(field)) cancellation.set(field,payload.get(field));
                }
                payload=cancellation;
            }
            case "INVENTORY_SNAPSHOT" -> path=path("inventory",scope)+"/reconciliations";
            default -> { return InboundMailbox.Outcome.failure("UNSUPPORTED_TRANSACTION_TYPE",false); }
        }
        return outcome(claim.type(),payload,http.business("POST",path,json.writeValueAsString(payload),token,key,version));
    }

    private InboundMailbox.Outcome item(Scope scope,InboundMailbox.Claim claim,JsonNode payload,String token,String key)
            throws IOException,InterruptedException {
        var attributes=payload.path("attributes");
        String code=attributes.path("code").asString("").strip().toUpperCase(java.util.Locale.ROOT);
        if (!code.matches("[A-Z0-9._-]{1,60}")) return InboundMailbox.Outcome.failure("INVALID_ITEM_CODE",false);
        String endpoint="/api/v1/master/tenants/"+scope.tenantId()+"/items";
        var existing=http.business("GET",endpoint+"?q="+code+"&size=50",null,token,null,null);
        if (!existing.success()) return outcome(claim.type(),payload,existing);
        for (var row:json.readTree(existing.body()).path("items")) {
            var stored=row.path("attributes");
            if (!code.equals(stored.path("code").asString())) continue;
            boolean matches=row.path("status").asString("").equals(payload.path("status").asString("ACTIVE"));
            for (var field:attributes.properties()) {
                if (!"code".equals(field.getKey()) && !field.getValue().asString("").equals(stored.path(field.getKey()).asString(""))) {
                    matches=false;
                }
            }
            return matches?new InboundMailbox.Outcome(null,false,IntegrationPayload.masked(json,payload),
                    positiveId(row.path("id")),null):InboundMailbox.Outcome.failure("ITEM_REFERENCE_CONFLICT",false);
        }
        return outcome(claim.type(),payload,http.business("POST",endpoint,json.writeValueAsString(payload),token,key,null));
    }

    private InboundMailbox.Outcome outcome(String type,JsonNode payload,OperationsHttp.Response response) {
        var masked=IntegrationPayload.masked(json,payload);
        if (!response.success()) {
            var retry=response.status()>=500 || response.status()==429 || response.status()==401 || response.status()==403;
            String code=retry?"BUSINESS_API_UNAVAILABLE":switch (response.status()) {
                case 409,412 -> "BUSINESS_CONFLICT";
                case 404 -> "BUSINESS_REFERENCE_MISSING";
                default -> "DOMAIN_VALIDATION_REJECTED";
            };
            return new InboundMailbox.Outcome(code,retry,masked,null,response.correlation());
        }
        var result=json.readTree(response.body());
        Long id=positiveId(result.path("id"));
        if (id==null && "ORDER_CANCELLATION".equals(type)) id=positiveId(result.path("order_id"));
        return new InboundMailbox.Outcome(null,false,masked,id,response.correlation());
    }

    static Long positiveId(JsonNode value) {
        var text=value.asString("");
        return text.matches("[1-9][0-9]{0,17}")?Long.valueOf(text):null;
    }

    static String path(String area,Scope scope) {
        return "/api/v1/"+area+"/tenants/"+scope.tenantId()+"/warehouses/"+scope.warehouseId();
    }

    @Configuration(proxyBeanMethods=false)
    @Profile("local")
    static class Handlers {
        @Bean JobHandlers.Handler inboundProcess(InboundProcessing worker) {
            return new MailboxJob("INBOUND_PROCESS",worker,null,false);
        }
        @Bean JobHandlers.Handler retryMessages(InboundProcessing worker) {
            return new MailboxJob("MESSAGE_RETRY",worker,null,true);
        }
        @Bean JobHandlers.Handler reconcileInventory(InboundProcessing worker) {
            return new MailboxJob("RECONCILIATION",worker,"INVENTORY_SNAPSHOT",false);
        }
    }
    private record MailboxJob(String type,InboundProcessing worker,String transaction,boolean retry) implements JobHandlers.Handler {
        @Override public void validate(JsonNode parameters) { JobHandlers.emptyParameters(parameters); }
        @Override public long run(JobHandlers.Work request) throws InterruptedException { return worker.run(request,transaction,retry); }
    }
}
