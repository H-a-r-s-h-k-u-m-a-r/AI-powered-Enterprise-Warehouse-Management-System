package com.warehouseos.outbound;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Locale;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import static com.warehouseos.inbound.OpsDatabase.*;

@Component
@Profile("local")
class OutboundData {
    static final String READ = "outbound.read";
    static final String CREATE = "outbound.create";
    static final String MODIFY = "outbound.modify";
    static final String IMPORT = "outbound.import";
    static final String HOLD = "outbound.hold";
    static final String CANCEL = "outbound.cancel";
    static final String SPLIT = "outbound.split";
    static final String BACKORDER = "outbound.backorder";
    static final String EVALUATE = "outbound.evaluate";
    static final String DIAGNOSTICS = "outbound.diagnostics";
    static final String POLICY = "outbound.policy";
    static final String ORDER = "outbound.outbound_order";
    static final String LINE = "outbound.outbound_order_line";
    static final String FULFILLMENT = "outbound.order_fulfillment";

    private final OpsDatabase db;

    OutboundData(OpsDatabase db) { this.db = db; }

    Scope lock(long tenant, long warehouse, String permission) {
        var scope = db.scope(tenant,warehouse,permission);
        db.lock(scope);
        return scope;
    }

    void change(Scope scope, String action, String entity, Map<String,Object> before, Map<String,Object> after) {
        db.audit(action, entity, scope, before, after);
    }

    void history(Scope scope,long order, Long line, Object previous,Object status,String action,Long reason,String notes) {
        db.insert("outbound.order_status_history",scope,v("order_id",order,"line_id",line,"previous_status",previous,
                "status",status,"action",action,"reason_code_id",reason,"notes",notes,
                "actor_id",db.actor(),"correlation_id",db.correlation()));
    }

    void event(Scope scope,String event,Map<String,Object> order,Map<String,Object> details) {
        var payload = v("schema_version",1,"order_id",order.get("id"),"order_code",order.get("code"),
                "order_version",order.get("version"),"source_system",order.get("source_system"),
                "external_reference",order.get("external_reference"),"status",order.get("status"));
        payload.putAll(details);
        db.event("outbound.order."+event,"outbound_order",scope,number(order,"id"),payload);
    }

    void reason(Scope scope,long id,String type) {
        if (db.count("""
                SELECT count(*) FROM master.reason_code WHERE tenant_id=:tenant_id AND id=:id
                  AND transaction_type=:type AND status='ACTIVE'
                """,scope,v("id",id,"type",type)) != 1) throw invalid("Choose an active " + type.toLowerCase(Locale.ROOT) + " reason code.");
    }

    static String code(String value) {
        return value == null || value.isBlank() ? null : value.strip().toUpperCase(Locale.ROOT);
    }

    static String text(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    static Long id(Map<String,Object> row, String field) {
        return row == null || row.get(field) == null ? null : number(row,field);
    }

    static OffsetDateTime now() { return OffsetDateTime.now(ZoneOffset.UTC); }
}
