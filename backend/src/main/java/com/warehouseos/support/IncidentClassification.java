package com.warehouseos.support;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import static com.warehouseos.inbound.OpsDatabase.v;

@Component
@Profile("local")
class IncidentClassification {
    private record Signal(String category, String terms) {}
    private record NamedEntity(SupportSource.Entity entity, String terms) {}
    private static final List<Signal> DOMAINS = List.of(
            new Signal("INBOUND", "asn|inbound"), new Signal("RECEIVING", "receipt|receiving"), new Signal("PUTAWAY", "putaway"),
            new Signal("INVENTORY", "inventory|reconciliation|variance"), new Signal("OUTBOUND", "outbound|order"),
            new Signal("WAVE", "wave"), new Signal("ALLOCATION", "allocation"), new Signal("REPLENISHMENT", "replenishment"),
            new Signal("PICKING", "pick|picking"), new Signal("PACKING", "carton|packing"), new Signal("SHIPPING", "shipment|shipping"),
            new Signal("LOADING", "load|loading"), new Signal("YARD", "trailer|yard"), new Signal("SCHEDULER", "job|worker|scheduler"),
            new Signal("INTEGRATOR", "message|integration|outbox|delivery"), new Signal("DATABASE", "index|database"),
            new Signal("APPLICATION", "heartbeat|health"),
            new Signal("AUTOMATION", "automation|ptl|sorter|printer|controller"));
    private static final List<NamedEntity> ENTITIES = List.of(
            new NamedEntity(SupportSource.Entity.ASN,"asn"), new NamedEntity(SupportSource.Entity.RECONCILIATION,"reconciliation"),
            new NamedEntity(SupportSource.Entity.ORDER,"order"), new NamedEntity(SupportSource.Entity.WAVE,"wave"),
            new NamedEntity(SupportSource.Entity.TASK,"task"), new NamedEntity(SupportSource.Entity.LOAD,"load"),
            new NamedEntity(SupportSource.Entity.SHIPMENT,"shipment"), new NamedEntity(SupportSource.Entity.TRAILER_VISIT,"trailer visit"),
            new NamedEntity(SupportSource.Entity.JOB_EXECUTION,"job execution|execution"),
            new NamedEntity(SupportSource.Entity.INTEGRATION_MESSAGE,"integration message|message"),
            new NamedEntity(SupportSource.Entity.DELIVERY,"delivery"),
            new NamedEntity(SupportSource.Entity.AUTOMATION_FINDING,"automation finding|automation exception"));
    private final OpsDatabase db;
    private final Clock clock = Clock.systemUTC();

    IncidentClassification(OpsDatabase db) { this.db = db; }

    Map<String,Object> classify(Scope scope, String symptoms) {
        var text = symptoms.toLowerCase(Locale.ROOT);
        var categories = DOMAINS.stream().filter(signal -> Pattern.compile("\\b(?:"+signal.terms()+")\\b").matcher(text).find())
                .map(Signal::category).toList();
        List<Map<String,Object>> possible = new ArrayList<>();
        for (var candidate : ENTITIES) {
            var pattern = Pattern.compile("\\b(?:"+candidate.terms()+")\\s+(?:id\\s*)?#?([1-9][0-9]{0,17})\\b").matcher(text);
            while (pattern.find()) {
                var id = Long.parseLong(pattern.group(1));
                var entity = candidate.entity();
                if (db.can(scope,entity.permission) && db.count("SELECT count(*) FROM "+entity.table
                        +" WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id", scope,v("id",id))==1) {
                    var match = v("type",entity.name(),"id",Long.toString(id));
                    if (!possible.contains(match)) possible.add(match);
                }
            }
        }
        var result = v("suggestedCategory", categories.size()==1?categories.getFirst():null,
                "categories",categories,"affected",possible.size()==1?possible.getFirst():null,
                "clarification",possible.size()!=1?"Confirm one typed record ID in the current warehouse.":
                        categories.size()!=1?"Choose the primary incident category.":null);
        boolean today=Pattern.compile("\\btoday\\b").matcher(text).find();
        boolean yesterday=Pattern.compile("\\byesterday\\b").matcher(text).find();
        if (today!=yesterday) {
            var zone = db.optional("SELECT time_zone FROM config.outbound_policy_effective WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id",
                    scope, Map.of());
            if (zone != null) {
                var businessZone=ZoneId.of((String) zone.get("time_zone"));
                var day=LocalDate.now(clock.withZone(businessZone)).minusDays(yesterday?1:0);
                result.put("localBusinessDate",day.toString());
                result.put("timeZone",businessZone.getId());
                result.put("from",day.atStartOfDay(businessZone).toOffsetDateTime().toString());
                result.put("through",day.plusDays(1).atStartOfDay(businessZone).minusNanos(1).toOffsetDateTime().toString());
            }
        }
        return result;
    }
}
