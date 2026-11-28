package com.warehouseos.operations;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class OutboxDelivery {
    static final String DELIVERY="event.outbox_delivery";
    record Claim(Scope scope,long delivery,long attempt,long event,long subscription,UUID claimToken,UUID correlation,
                 String reference,String secret,int timeout,String policy,int number,int maxAttempts,int retrySeconds,
                 String kind,String aggregateType,long aggregateId,String observed,String body,String aliases) {}
    record Result(String error,Integer httpStatus,Integer size,boolean acknowledged,boolean retryable) {}
    private final OpsDatabase db;

    OutboxDelivery(OpsDatabase db) { this.db=db; }

    @Transactional
    public int materialize(Scope scope) {
        return db.execute("""
                INSERT INTO event.outbox_delivery(tenant_id,warehouse_id,subscription_id,event_id,status)
                SELECT :tenant_id,:warehouse_id,s.id,e.id,'QUEUED'
                FROM event.delivery_subscription s JOIN event.outbox_event e
                  ON (s.tenant_id,s.warehouse_id,s.event_type)=(e.tenant_id,e.warehouse_id,e.event_type)
                JOIN integration.interface_definition f ON f.id=s.interface_id
                JOIN integration.external_system sys ON sys.id=f.system_id AND sys.enabled
                WHERE s.tenant_id=:tenant_id AND s.warehouse_id=:warehouse_id AND s.active AND e.id>s.after_event_id
                  AND NOT EXISTS (SELECT 1 FROM event.outbox_delivery existing WHERE existing.subscription_id=s.id AND existing.event_id=e.id)
                ORDER BY e.id,s.id LIMIT 100
                ON CONFLICT (tenant_id,warehouse_id,subscription_id,event_id) DO NOTHING
                """,scope,Map.of());
    }

    @Transactional
    public Claim claim(Scope scope) {
        var row=db.optional("""
                SELECT d.*,e.event_type,e.aggregate_type,e.aggregate_id,e.created_at AS observed,e.correlation_id,
                       e.payload::text AS body,endpoint.destination_ref,endpoint.secret_ref,f.acknowledgement,
                       f.timeout_seconds,f.max_attempts,f.initial_retry_seconds,COALESCE(a.aliases,'{}')::text AS aliases
                FROM event.outbox_delivery d JOIN event.delivery_subscription s ON s.id=d.subscription_id AND s.active
                JOIN event.outbox_event e ON e.id=d.event_id
                JOIN integration.interface_definition f ON f.id=s.interface_id
                JOIN integration.external_system sys ON sys.id=f.system_id AND sys.enabled
                JOIN integration.endpoint endpoint ON endpoint.id=f.endpoint_id AND endpoint.enabled
                LEFT JOIN integration.transformation a ON a.id=f.mapping_id
                WHERE d.tenant_id=:tenant_id AND d.warehouse_id=:warehouse_id
                  AND ((d.status IN ('QUEUED','RETRY_WAIT') AND d.available_at<=statement_timestamp())
                    OR (d.status='DELIVERING' AND d.lease_until<=statement_timestamp()))
                ORDER BY d.available_at,d.id LIMIT 1 FOR UPDATE OF d SKIP LOCKED
                """,scope,Map.of());
        if (row==null) return null;
        long id=number(row,"id");
        int number=(int)number(row,"retry_count")+1;
        int all=(int)number(row,"attempt_count")+1;
        int timeout=(int)number(row,"timeout_seconds");
        boolean abandoned="DELIVERING".equals(row.get("status"));
        if (abandoned) db.execute("""
                UPDATE event.delivery_attempt SET status='STALE',finished_at=clock_timestamp(),error_code='DELIVERY_LEASE_EXPIRED'
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND delivery_id=:id AND status='RUNNING'
                """,scope,v("id",id));
        if (abandoned && number>number(row,"max_attempts")) {
            db.revise(DELIVERY,scope,row,v("status","DEAD_LETTER","claim_token",null,"lease_until",null,
                    "last_error_code","DELIVERY_LEASE_EXPIRED"));
            return null;
        }
        var token=UUID.randomUUID();
        db.revise(DELIVERY,scope,row,v("status","DELIVERING","lease_until",JobCatalog.at(Instant.now().plusSeconds(timeout+15)),
                "claim_token",token,"attempt_count",all,"retry_count",number));
        var attempt=db.insert("event.delivery_attempt",scope,v("delivery_id",id,"attempt_number",all,"status","RUNNING",
                "correlation_id",row.get("correlation_id")));
        return new Claim(scope,id,number(attempt,"id"),number(row,"event_id"),number(row,"subscription_id"),token,
                (UUID)row.get("correlation_id"),(String)row.get("destination_ref"),(String)row.get("secret_ref"),timeout,
                (String)row.get("acknowledgement"),number,(int)number(row,"max_attempts"),(int)number(row,"initial_retry_seconds"),
                (String)row.get("event_type"),(String)row.get("aggregate_type"),number(row,"aggregate_id"),JobCatalog.instant(row.get("observed")).toString(),
                (String)row.get("body"),(String)row.get("aliases"));
    }

    @Transactional
    public void finish(Claim claim,Result response) {
        var scope=claim.scope();
        var delivery=db.optional("""
                SELECT id,version FROM event.outbox_delivery WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND id=:id AND claim_token=:token AND lease_until>statement_timestamp() FOR UPDATE
                """,scope,v("id",claim.delivery(),"token",claim.claimToken()));
        if (delivery==null) return;
        boolean success=response.error()==null;
        boolean retry=!success && response.retryable() && claim.number()<claim.maxAttempts();
        var now=Instant.now();
        var state=success?response.acknowledged()?"ACKNOWLEDGED":"DELIVERED":retry?"RETRY_WAIT":"DEAD_LETTER";
        db.revise(DELIVERY,scope,delivery,v("status",state,"claim_token",null,"lease_until",null,"last_error_code",response.error(),
                "confirmed_at",success?JobCatalog.at(now):null,"available_at",
                JobCatalog.at(retry?now.plusSeconds(InboundMailbox.backoff(claim.retrySeconds(),claim.number())):now)));
        db.execute("""
                UPDATE event.delivery_attempt SET status=:status,finished_at=clock_timestamp(),http_status=:http,response_size=:size,error_code=:error
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id AND status='RUNNING'
                """,scope,v("status",success?state:"FAILED","http",response.httpStatus(),"size",response.size(),"error",response.error(),"id",claim.attempt()));
        if (response.acknowledged()) db.insert("event.delivery_acknowledgement",scope,
                v("attempt_id",claim.attempt(),"external_event_id",Long.toString(claim.event())));
        if (success) db.execute("""
                INSERT INTO event.delivery_checkpoint(tenant_id,warehouse_id,subscription_id,last_confirmed_event_id)
                VALUES (:tenant_id,:warehouse_id,:subscription,:event)
                ON CONFLICT (tenant_id,warehouse_id,subscription_id) DO UPDATE
                  SET last_confirmed_event_id=greatest(event.delivery_checkpoint.last_confirmed_event_id,excluded.last_confirmed_event_id),
                      confirmed_at=clock_timestamp()
                """,scope,v("subscription",claim.subscription(),"event",claim.event()));
        db.insert("monitoring.operational_log",scope,v("service","outbox","severity",success?"INFO":"ERROR",
                "code",success?state:response.error(),"correlation_id",claim.correlation()));
    }
}

@Service
@Profile("local")
class OutboxWorker implements JobHandlers.Handler {
    private final OutboxDelivery store;
    private final OperationsHttp http;
    private final ObjectMapper json;
    OutboxWorker(OutboxDelivery store,OperationsHttp http,ObjectMapper json) {
        this.store=store;this.http=http;this.json=json;
    }
    @Override public String type() { return "OUTBOX_DELIVERY"; }
    @Override public void validate(JsonNode parameters) { JobHandlers.emptyParameters(parameters); }
    @Override public long run(JobHandlers.Work work) throws InterruptedException {
        store.materialize(work.scope());
        long delivered=0;
        for (int index=0;index<20;index++) {
            if (Thread.interrupted()) throw new InterruptedException();
            var claim=store.claim(work.scope());
            if (claim==null) break;
            OutboxDelivery.Result result;
            try {
                result=send(claim);
            } catch (IOException unavailable) {
                result=new OutboxDelivery.Result("HTTP_UNAVAILABLE",null,null,false,true);
            } catch (org.springframework.web.server.ResponseStatusException notApproved) {
                result=new OutboxDelivery.Result("ENDPOINT_UNAVAILABLE",null,null,false,true);
            } catch (InterruptedException interrupted) {
                store.finish(claim,new OutboxDelivery.Result("DELIVERY_INTERRUPTED",null,null,false,true));
                throw interrupted;
            }
            store.finish(claim,result);
            if (result.error()==null) delivered++;
        }
        return delivered;
    }

    OutboxDelivery.Result send(OutboxDelivery.Claim claim) throws IOException,InterruptedException {
        String id=Long.toString(claim.event());
        JsonNode payload;
        try {payload=IntegrationPayload.transform(json,json.readTree(claim.body()),json.readTree(claim.aliases()));}
        catch (RuntimeException invalid) {return new OutboxDelivery.Result("INVALID_TRANSFORMATION",null,null,false,false);}
        var envelope=v("id",id,"schema_version",1,"type",claim.kind(),"tenant_id",claim.scope().tenantId().toString(),
                "warehouse_id",claim.scope().warehouseId().toString(),"aggregate_type",claim.aggregateType(),
                "aggregate_id",Long.toString(claim.aggregateId()),"correlation_id",claim.correlation().toString(),
                "occurred_at",claim.observed(),"payload",payload);
        var response=http.deliver(claim.reference(),claim.secret(),claim.timeout(),json.writeValueAsString(envelope),id,claim.correlation());
        if (!response.success()) {
            var retry=response.status()>=500 || response.status()==429;
            return new OutboxDelivery.Result(retry?"HTTP_UNAVAILABLE":"HTTP_REJECTED",response.status(),response.body().length,false,retry);
        }
        boolean explicit="EVENT_ID".equals(claim.policy());
        if (explicit && !id.equals(response.ack())) return new OutboxDelivery.Result("ACK_MISSING",response.status(),response.body().length,false,true);
        return new OutboxDelivery.Result(null,response.status(),response.body().length,explicit,false);
    }
}
