package com.warehouseos.operations;

import java.util.List;
import java.util.Map;
import com.warehouseos.inbound.OpsDatabase;
import com.warehouseos.iam.Scope;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class IntegrationConfiguration {
    static final String SYSTEM="integration.external_system", INTERFACE="integration.interface_definition",
            MAPPING="integration.transformation", ENDPOINT="integration.endpoint", SUBSCRIPTION="event.delivery_subscription";
    static final List<String> EVENTS=List.of("receipt.completed","inventory.adjusted","inventory.reconciliation.completed",
            "order.partially.shipped","order.shipped","shipment.confirmed","trailer.dispatched");
    record SystemDefinition(@NotBlank @Size(max=64) String code,@NotBlank @Size(max=120) String name,@Positive Long identityId) {}
    record Endpoint(@NotBlank @Size(max=64) String code,@Positive long systemId,
                    @NotBlank @Pattern(regexp="[A-Z][A-Z0-9_]{0,63}") String destinationRef,
                    @Pattern(regexp="[A-Z][A-Z0-9_]{0,63}") String secretRef) {}
    record Mapping(@NotBlank @Size(max=64) String code,@NotNull @Size(max=50) Map<String,String> aliases) {}
    record Interface(@Positive long systemId,@NotBlank @Size(max=64) String code,
                     @NotBlank @Pattern(regexp="INBOUND|OUTBOUND") String direction,
                     @NotBlank @Pattern(regexp="ITEM|PURCHASE_ORDER|ASN|OUTBOUND_ORDER|ORDER_CANCELLATION|INVENTORY_SNAPSHOT|BUSINESS_EVENT") String transactionType,
                     @NotBlank @Pattern(regexp="REST_JSON|CSV|WEBHOOK|HTTP") String transport,
                     @Min(1) @Max(1) int schemaVersion,@Positive Long mappingId,@Positive Long endpointId,
                     @NotBlank @Pattern(regexp="HTTP_OK|EVENT_ID") String acknowledgement,
                     @Min(1) @Max(60) int timeoutSeconds,@Min(1) @Max(10) int maxAttempts,@Min(1) @Max(3600) int initialRetrySeconds) {}
    record Subscription(@Positive long interfaceId,@NotBlank @Size(max=80) String eventType,@PositiveOrZero long afterEventId) {}

    private final OpsDatabase db;
    private final OperationsHttp http;
    private final ObjectMapper json;

    IntegrationConfiguration(OpsDatabase db,OperationsHttp http,ObjectMapper json) {
        this.db=db;this.http=http;this.json=json;
    }

    @Transactional
    public Map<String,Object> system(long tenant,long warehouse,SystemDefinition input) {
        var scope=configuration(tenant,warehouse);
        if (input.identityId()!=null && db.count("""
                SELECT count(*) FROM iam.service_account a JOIN iam.user_warehouse w ON w.user_id=a.user_id
                JOIN iam.user_profile p ON p.id=a.user_id
                WHERE a.id=:identity AND w.tenant_id=:tenant_id AND w.warehouse_id=:warehouse_id AND a.enabled AND p.enabled
                """,scope,v("identity",input.identityId()))!=1) throw invalid("Choose an active service identity assigned to this warehouse.");
        return record(scope,"CREATE",SYSTEM,v("code",JobCatalog.identifier(input.code()),"name",input.name().strip(),"identity_id",input.identityId()));
    }

    @Transactional
    public Map<String,Object> endpoint(long tenant,long warehouse,Endpoint input) {
        var scope=configuration(tenant,warehouse);
        db.find(SYSTEM,scope,input.systemId());
        http.endpoint(input.destinationRef());
        return record(scope,"CREATE",ENDPOINT,v("code",JobCatalog.identifier(input.code()),"system_id",input.systemId(),
                "transport","HTTP","destination_ref",input.destinationRef(),"secret_ref",input.secretRef()));
    }

    @Transactional
    public Map<String,Object> mapping(long tenant,long warehouse,String expected,Mapping input) {
        var scope=configuration(tenant,warehouse);
        var aliases=input.aliases();
        if (!aliases.entrySet().stream().allMatch(field->IntegrationPayload.safeField(field.getKey()) && IntegrationPayload.safeField(field.getValue()))
                || aliases.values().stream().distinct().count()!=aliases.size()) throw invalid("Mappings need unique safe JSON field names.");
        String code=JobCatalog.identifier(input.code());
        long previous=db.count("""
                SELECT COALESCE(max(revision),0)::bigint FROM integration.transformation
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND code=:code
                """,scope,v("code",code));
        match(expected,previous);
        var row=db.one("""
                INSERT INTO integration.transformation(tenant_id,warehouse_id,code,revision,aliases,created_by,correlation_id)
                  VALUES (:tenant_id,:warehouse_id,:code,:revision,CAST(:aliases AS jsonb),:actor,:correlation)
                RETURNING id,code,revision,created_at
                """,scope,v("code",code,"revision",previous+1,"aliases",json.writeValueAsString(aliases),"actor",db.actor(),
                "correlation",db.correlation()),"Versioned transformation");
        db.audit("CREATE","integration_transformation",scope,null,row);
        return present(row);
    }

    @Transactional
    public Map<String,Object> definition(long tenant,long warehouse,String expected,Interface input) {
        var scope=configuration(tenant,warehouse);
        var system=db.find(SYSTEM,scope,input.systemId());
        boolean outbound="OUTBOUND".equals(input.direction());
        if (outbound!= "BUSINESS_EVENT".equals(input.transactionType()) || outbound!="HTTP".equals(input.transport())
                || outbound!=(input.endpointId()!=null)) throw invalid("The transport, direction and transaction type must match.");
        if (!outbound && system.get("identity_id")==null) throw invalid("Bind an authenticated service identity before enabling intake.");
        if ("OUTBOUND_ORDER".equals(input.transactionType()) && !List.of("RMS","OMS","ERP").contains(system.get("code"))) {
            throw invalid("Order intake needs a registered RMS, OMS or ERP source code.");
        }
        if (input.mappingId()!=null) db.find(MAPPING,scope,input.mappingId());
        if (input.endpointId()!=null) {
            var endpoint=db.find(ENDPOINT,scope,input.endpointId());
            if (number(endpoint,"system_id")!=input.systemId()) throw invalid("Choose an endpoint registered to this external system.");
            http.endpoint((String)endpoint.get("destination_ref"));
        }
        String code=JobCatalog.identifier(input.code());
        var before=db.optional("""
                SELECT * FROM integration.interface_definition WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND system_id=:system AND code=:code AND active
                """,scope,v("system",input.systemId(),"code",code));
        long revision=before==null?0:number(before,"revision");
        match(expected,revision);
        if (before!=null) db.execute("""
                UPDATE integration.interface_definition SET active=false
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id AND active
                """,scope,v("id",before.get("id")));
        var row=db.insert(INTERFACE,scope,v("system_id",input.systemId(),"code",code,"revision",revision+1,
                "direction",input.direction(),"transaction_type",input.transactionType(),"transport",input.transport(),
                "schema_version",input.schemaVersion(),"mapping_id",input.mappingId(),"endpoint_id",input.endpointId(),
                "acknowledgement",input.acknowledgement(),"timeout_seconds",input.timeoutSeconds(),"max_attempts",input.maxAttempts(),
                "initial_retry_seconds",input.initialRetrySeconds(),"created_by",db.actor(),"correlation_id",db.correlation()));
        db.audit("PUBLISH","integration_interface",scope,before,row);
        return present(row);
    }

    @Transactional
    public Map<String,Object> subscribe(long tenant,long warehouse,Subscription input) {
        var scope=configuration(tenant,warehouse);
        var definition=db.find(INTERFACE,scope,input.interfaceId());
        if (!"OUTBOUND".equals(definition.get("direction")) || !Boolean.TRUE.equals(definition.get("active"))
                || !EVENTS.contains(input.eventType())) throw invalid("Choose an effective outbound interface and a supported event type.");
        return record(scope,"SUBSCRIBE",SUBSCRIPTION,v("interface_id",input.interfaceId(),"event_type",input.eventType(),"after_event_id",input.afterEventId()));
    }

    @Transactional
    public Map<String,Object> changeState(long tenant,long warehouse,String resource,long id,String expected,
            boolean enabled,JobCatalog.Reason reason) {
        var scope=configuration(tenant,warehouse);
        String table=switch (resource) {
            case "systems" -> SYSTEM;
            case "endpoints" -> ENDPOINT;
            case "subscriptions" -> SUBSCRIPTION;
            default -> throw invalid("Choose an approved integration resource.");
        };
        var before=db.find(table,scope,id);
        match(expected,number(before,"version"));
        if (enabled && ENDPOINT.equals(table)) http.endpoint((String)before.get("destination_ref"));
        var changed=db.revise(table,scope,before,v(SUBSCRIPTION.equals(table)?"active":"enabled",enabled));
        var audit=new java.util.LinkedHashMap<>(changed);
        audit.put("reason",reason.reason().strip());
        db.audit(enabled?"ENABLE":"DISABLE",table.substring(table.indexOf('.')+1),scope,before,audit);
        return present(changed);
    }

    private Map<String,Object> record(Scope scope,String action,String table,Map<String,Object> input) {
        var row=db.insert(table,scope,input);
        db.audit(action,table.substring(table.indexOf('.')+1),scope,null,row);
        return present(row);
    }

    private Scope configuration(long tenant,long warehouse) {
        var scope=db.scope(tenant,warehouse,"integration.configure");
        db.lock(scope);
        return scope;
    }
}
