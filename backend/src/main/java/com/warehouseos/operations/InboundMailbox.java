package com.warehouseos.operations;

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
import static com.warehouseos.operations.IntegrationConfiguration.*;

@Service
@Profile("local")
class InboundMailbox {
    static final String MESSAGE="integration.message";
    record Intake(boolean conflict,Map<String,Object> message) {}
    record Claim(Scope scope,long id,long attempt,UUID token,UUID correlation,String source,String type,String externalId,
                 String contentType,String raw,JsonNode aliases,int number,int maxAttempts,int retrySeconds) {}
    record Outcome(String error,boolean retryable,JsonNode transformed,Long businessId,UUID businessCorrelation) {
        static Outcome failure(String error,boolean retryable) { return new Outcome(error,retryable,null,null,null); }
    }
    private final OpsDatabase db;
    private final ObjectMapper json;

    InboundMailbox(OpsDatabase db,ObjectMapper json) {this.db=db;this.json=json;}

    @Transactional
    public Intake receive(long tenant,long warehouse,long interfaceId,String externalId,int schema,String contentType,String body) {
        var scope=db.scope(tenant,warehouse,"integration.ingest");
        db.lock(scope);
        var relation=db.one("""
                SELECT f.*,s.code AS source FROM integration.interface_definition f
                JOIN integration.external_system s ON s.id=f.system_id AND s.enabled
                JOIN iam.service_account a ON a.id=s.identity_id AND a.enabled AND a.user_id=:actor
                WHERE f.tenant_id=:tenant_id AND f.warehouse_id=:warehouse_id AND f.id=:id AND f.direction='INBOUND'
                """,scope,v("actor",db.actor(),"id",interfaceId),"Inbound interface for this service identity");
        if (number(relation,"schema_version")!=schema || ("CSV".equals(relation.get("transport")))!= "text/csv".equals(contentType)) {
            throw invalid("The format or schema version differs from the interface contract.");
        }
        var fingerprint=db.fingerprint(v("interface",interfaceId,"media",contentType,"raw",body));
        var previous=db.optional("""
                SELECT * FROM integration.message WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND system_id=:system AND external_id=:external
                """,scope,v("system",relation.get("system_id"),"external",externalId));
        if (previous!=null) {
            boolean duplicate=!fingerprint.equals(previous.get("fingerprint"));
            if (duplicate) db.insert("monitoring.operational_log",scope,v("message_id",previous.get("id"),"service","integrator",
                    "severity","WARNING","code","DUPLICATE_EXTERNAL_MESSAGE","correlation_id",db.correlation()));
            return new Intake(duplicate,present(previous));
        }
        if (!Boolean.TRUE.equals(relation.get("active"))) throw conflict("Use the effective interface revision.");
        JsonNode masked;
        try { masked=IntegrationPayload.masked(json,IntegrationPayload.parse(json,contentType,body)); }
        catch (RuntimeException malformed) { masked=json.createObjectNode().put("state","INVALID_PAYLOAD"); }
        var message=db.insert(MESSAGE,scope,v("system_id",relation.get("system_id"),"interface_id",interfaceId,"external_id",externalId,
                "fingerprint",fingerprint,"content_type",contentType,"correlation_id",db.correlation(),"received_by",db.actor(),"status","RECEIVED"));
        db.execute("""
                INSERT INTO integration.message_payload(tenant_id,warehouse_id,message_id,original,masked)
                VALUES (:tenant_id,:warehouse_id,:message,:original,CAST(:masked AS jsonb))
                """,scope,v("message",message.get("id"),"original",body,"masked",json.writeValueAsString(masked)));
        db.audit("RECEIVE","integration_message",scope,null,message);
        return new Intake(false,present(message));
    }

    @Transactional
    public Claim claim(Scope scope,String type,boolean retryOnly) {
        var row=db.optional("""
                SELECT m.*,s.code AS source,f.transaction_type,f.max_attempts,f.initial_retry_seconds,b.original,
                    COALESCE(a.aliases,'{}')::text AS aliases
                FROM integration.message m
                JOIN integration.message_payload b ON b.message_id=m.id AND b.tenant_id=m.tenant_id AND b.warehouse_id=m.warehouse_id
                JOIN integration.external_system s ON s.id=m.system_id AND s.enabled
                JOIN integration.interface_definition f ON f.id=m.interface_id
                LEFT JOIN integration.transformation a ON a.id=f.mapping_id
                WHERE m.tenant_id=:tenant_id AND m.warehouse_id=:warehouse_id
                  AND ((m.status='RETRY_WAIT' OR NOT :retry AND m.status='RECEIVED') AND m.available_at<=statement_timestamp()
                    OR m.status='PROCESSING' AND m.lease_until<=statement_timestamp())
                  AND (CAST(:type AS varchar) IS NULL OR f.transaction_type=:type)
                ORDER BY m.available_at,m.id LIMIT 1 FOR UPDATE OF m SKIP LOCKED
                """,scope,v("retry",retryOnly,"type",type));
        if (row==null) return null;
        long id=number(row,"id");
        int n=(int)number(row,"attempt_count")+1;
        boolean abandoned="PROCESSING".equals(row.get("status"));
        if (abandoned) db.execute("""
                UPDATE integration.message_attempt SET status='STALE',error_code='MESSAGE_LEASE_EXPIRED',finished_at=clock_timestamp()
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND message_id=:id AND status='RUNNING'
                """,scope,v("id",id));
        if (abandoned && n>number(row,"max_attempts")) {
            db.revise(MESSAGE,scope,row,v("status","DEAD_LETTER","claim_token",null,"lease_until",null,
                    "error_code","MESSAGE_LEASE_EXPIRED","handled_at",JobCatalog.at(Instant.now())));
            return null;
        }
        var token=UUID.randomUUID();
        db.revise(MESSAGE,scope,row,v("status","PROCESSING","claim_token",token,
                "lease_until",JobCatalog.at(Instant.now().plusSeconds(45)),"attempt_count",n));
        var attempt=db.insert("integration.message_attempt",scope,v("message_id",id,"attempt_number",n,"status","RUNNING",
                "correlation_id",row.get("correlation_id")));
        return new Claim(scope,id,number(attempt,"id"),token,(UUID)row.get("correlation_id"),(String)row.get("source"),
                (String)row.get("transaction_type"),(String)row.get("external_id"),(String)row.get("content_type"),
                (String)row.get("original"),json.readTree((String)row.get("aliases")),n,(int)number(row,"max_attempts"),
                (int)number(row,"initial_retry_seconds"));
    }

    @Transactional
    public void finish(Claim claim,Outcome result) {
        var scope=claim.scope();
        var row=db.optional("""
                SELECT id,version FROM integration.message WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND id=:id AND claim_token=:token AND lease_until>statement_timestamp() FOR UPDATE
                """,scope,v("id",claim.id(),"token",claim.token()));
        if (row==null) return;
        boolean success=result.error()==null;
        boolean retry=!success && result.retryable() && claim.number()<claim.maxAttempts();
        var now=Instant.now();
        db.revise(MESSAGE,scope,row,v("status",success?"PROCESSED":retry?"RETRY_WAIT":"DEAD_LETTER","claim_token",null,"lease_until",null,
                "handled_at",JobCatalog.at(now),"error_code",result.error(),"available_at",
                JobCatalog.at(retry?now.plusSeconds(backoff(claim.retrySeconds(),claim.number())):now)));
        db.execute("""
                UPDATE integration.message_attempt SET status=:state,finished_at=clock_timestamp(),error_code=:error,
                    transformed_masked=CAST(:transformed AS jsonb),business_kind=:kind,business_id=:business_id,business_correlation_id=:related
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:attempt AND status='RUNNING'
                """,scope,v("attempt",claim.attempt(),"state",success?"PROCESSED":"FAILED","error",result.error(),
                "transformed",result.transformed()==null?null:json.writeValueAsString(result.transformed()),"kind",claim.type(),
                "business_id",result.businessId(),"related",result.businessCorrelation()));
        db.insert("integration.message_detail",scope,v("attempt_id",claim.attempt(),"code",success?"DOMAIN_ACCEPTED":result.error(),
                "business_id",result.businessId()));
        db.insert("monitoring.operational_log",scope,v("message_id",claim.id(),"service","integrator",
                "severity",success?"INFO":"ERROR","code",success?"MESSAGE_PROCESSED":result.error(),"correlation_id",claim.correlation()));
    }

    static long backoff(int initial,int attempt) {
        long delay=Math.min(3600L,(long)initial*(1L<<Math.min(10,Math.max(0,attempt-1))));
        return Math.min(3600,delay+java.util.concurrent.ThreadLocalRandom.current().nextLong(delay/4+1));
    }
}
