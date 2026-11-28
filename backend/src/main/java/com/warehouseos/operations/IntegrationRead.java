package com.warehouseos.operations;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import static java.util.Map.entry;
import static com.warehouseos.operations.OperatingReads.Resource;

@RestController
@Profile("local")
@RequestMapping("/api/v1/integration/tenants/{tenant}/warehouses/{warehouse}")
class IntegrationRead {
    private static final String READ="integration.read", PAYLOAD="integration.payload", DIAG="integration.diagnostics";
    private static final String INBOUND="""
            (SELECT m.id,m.tenant_id,m.warehouse_id,m.system_id,s.code AS source,m.interface_id,i.code AS interface_code,
                i.transaction_type,i.revision,i.schema_version,m.external_id,m.content_type,m.status,m.available_at,
                m.attempt_count,m.handled_at,m.error_code,m.version,m.created_at,m.correlation_id
             FROM integration.message m JOIN integration.external_system s ON s.id=m.system_id
             JOIN integration.interface_definition i ON i.id=m.interface_id)
            """;
    private static final String DELIVERIES="""
            (SELECT d.id,d.tenant_id,d.warehouse_id,d.event_id,d.subscription_id,d.status,d.available_at,d.attempt_count,
                 d.retry_count,d.last_error_code,d.confirmed_at,d.version,d.created_at,
                 s.interface_id,i.system_id,i.code AS interface_code,p.code AS destination,o.event_type,
                 o.aggregate_type,o.aggregate_id,o.correlation_id
             FROM event.outbox_delivery d JOIN event.delivery_subscription s ON s.id=d.subscription_id
             JOIN event.outbox_event o ON o.id=d.event_id JOIN integration.interface_definition i ON i.id=s.interface_id
             JOIN integration.external_system p ON p.id=i.system_id)
            """;
    private static final Map<String,String> MESSAGE_FILTERS=Map.of("status","status","system","system_id","interface","interface_id",
            "type","transaction_type","correlation","correlation_id","from","created_at","through","created_at");
    private static final Map<String,String> DELIVERY_FILTERS=Map.of("status","status","system","system_id","interface","interface_id",
            "type","event_type","correlation","correlation_id","from","created_at","through","created_at","parent","event_id");
    private static final Map<String,Resource> RESOURCES=Map.ofEntries(
            entry("dashboard",new Resource("""
                (SELECT (min(id)<<1) AS id,tenant_id,warehouse_id,'INBOUND' AS direction,status,count(*) AS record_count
                FROM integration.message GROUP BY tenant_id,warehouse_id,status
                UNION ALL
                SELECT (min(id)<<1)+1,tenant_id,warehouse_id,'OUTBOUND',status,count(*)
                FROM event.outbox_delivery GROUP BY tenant_id,warehouse_id,status)
                """,READ,"direction,status")),
            entry("systems",new Resource("integration.external_system",READ,"code,name")),
            entry("service-accounts",new Resource("""
                (SELECT a.id,w.tenant_id,w.warehouse_id,a.user_id,a.client_id AS code,p.display_name AS name,
                    a.enabled AND p.enabled AS enabled,a.created_at
                FROM iam.service_account a JOIN iam.user_profile p ON p.id=a.user_id
                    JOIN iam.user_warehouse w ON w.user_id=a.user_id)
                ""","integration.configure","code,name")),
            entry("endpoints",new Resource("integration.endpoint",READ,"code,transport",Map.of("parent","system_id"))),
            entry("interfaces",new Resource("integration.interface_definition",READ,"code,direction,transaction_type,transport",
                    Map.of("system","system_id","type","transaction_type","correlation","correlation_id"))),
            entry("transformations",new Resource("""
                (SELECT id,tenant_id,warehouse_id,code,revision,aliases::text AS aliases,created_at,correlation_id FROM integration.transformation)
                """,READ,"code")),
            entry("inbound",new Resource(INBOUND,READ,"source,interface_code,external_id,transaction_type,status,error_code,correlation_id",MESSAGE_FILTERS)),
            entry("deliveries",new Resource(DELIVERIES,READ,"interface_code,destination,event_type,status,last_error_code,correlation_id",DELIVERY_FILTERS)),
            entry("inbound-attempts",new Resource("""
                (SELECT id,tenant_id,warehouse_id,message_id,attempt_number,started_at,finished_at,status,error_code,
                    business_kind,business_id,correlation_id,business_correlation_id FROM integration.message_attempt)
                """,READ,"status,error_code,business_kind,correlation_id",Map.of("parent","message_id","status","status"))),
            entry("message-details",new Resource("integration.message_detail",READ,"code,field_name,business_id",Map.of("parent","attempt_id"))),
            entry("payloads",new Resource("""
                (SELECT p.message_id AS id,p.tenant_id,p.warehouse_id,m.external_id,m.content_type,p.masked::text AS masked_payload,
                    m.correlation_id,m.created_at FROM integration.message_payload p JOIN integration.message m ON m.id=p.message_id)
                """,PAYLOAD,"external_id,content_type,correlation_id")),
            entry("transformed-payloads",new Resource("""
                (SELECT id,tenant_id,warehouse_id,message_id,attempt_number,transformed_masked::text AS masked_payload,correlation_id
                   FROM integration.message_attempt WHERE transformed_masked IS NOT NULL)
                """,PAYLOAD,"message_id,correlation_id",Map.of("parent","message_id"))),
            entry("delivery-attempts",new Resource("event.delivery_attempt",READ,"status,error_code,correlation_id",Map.of("parent","delivery_id","status","status"))),
            entry("acknowledgements",new Resource("event.delivery_acknowledgement",READ,"external_event_id",Map.of("parent","attempt_id"))),
            entry("replays",new Resource("integration.replay_history",READ,"id,reason,correlation_id",Map.of("correlation","correlation_id"))),
            entry("outbox",new Resource("""
                (SELECT o.id,o.tenant_id,o.warehouse_id,o.event_type,o.aggregate_type,o.aggregate_id,o.correlation_id,o.created_at,
                    (SELECT count(*) FROM event.outbox_delivery d WHERE d.event_id=o.id) AS destinations
                 FROM event.outbox_event o)
                """,READ,"event_type,aggregate_type,aggregate_id,correlation_id",Map.of("type","event_type","correlation","correlation_id"))),
            entry("subscriptions",new Resource("event.delivery_subscription",READ,"event_type",Map.of("parent","interface_id"))),
            entry("checkpoints",new Resource("""
                (SELECT subscription_id AS id,tenant_id,warehouse_id,last_confirmed_event_id,confirmed_at FROM event.delivery_checkpoint)
                """,READ,"subscription_id,last_confirmed_event_id")),
            entry("diagnostics",new Resource("monitoring.operational_finding",DIAG,"code,reference_type,correlation_id",Map.of("status","code")))
    );
    private final OperatingReads reads;
    IntegrationRead(OperatingReads reads) {this.reads=reads;}

    @GetMapping("/{resource}")
    ResultPage<Map<String,Object>> list(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable String resource,@ModelAttribute @Valid CatalogPagination pagination,@ModelAttribute @Valid OperatingReads.Query query) {
        return reads.list(OperatingReads.select(RESOURCES,resource),tenant,warehouse,pagination,query);
    }

    @GetMapping("/{resource}/{id}")
    Map<String,Object> detail(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable String resource,@PathVariable @Positive long id) {
        return reads.detail(OperatingReads.select(RESOURCES,resource),tenant,warehouse,id);
    }
}
