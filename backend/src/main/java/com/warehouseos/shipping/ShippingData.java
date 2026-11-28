package com.warehouseos.shipping;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import static com.warehouseos.inbound.OpsDatabase.*;

@Component
@Profile("local")
class ShippingData {
    static final String ROOT = "/api/v1/shipping/tenants/{tenant}/warehouses/{warehouse}";
    static final String SHIPMENT = "shipping.shipment", LOAD = "loading.load_header", ASSIGNMENT = "loading.assignment",
            MEMBERSHIP = "shipping.shipment_carton", VISIT = "yard.trailer_visit", TRAILER = "yard.trailer",
            APPOINTMENT = "inbound.dock_appointment", CARTON = "packing.carton";
    static final String READ = "shipping.read", PLAN = "shipping.plan", LOAD_PLAN = "shipping.load_plan", YARD = "shipping.yard",
            RF_LOAD = "shipping.load", UNLOAD = "shipping.unload", VERIFY = "shipping.verify", CLOSE = "shipping.close",
            REOPEN = "shipping.reopen", CONFIRM = "shipping.confirm", DISPATCH = "shipping.dispatch", DOCUMENTS = "shipping.documents",
            DIAGNOSTICS = "shipping.diagnostics", CONFIGURE = "shipping.configure";
    final OpsDatabase db;

    record Policy(long revision, long outboundRevision, ZoneId timeZone, boolean allowPartial, boolean forceRoute,
                  boolean requireSeal, boolean requireManifest) {}
    record Dock(Map<String,Object> appointment, Map<String,Object> visit, Map<String,Object> trailer) {}

    ShippingData(OpsDatabase db) { this.db = db; }

    Scope lock(long tenant, long warehouse, String permission) {
        var scope = db.scope(tenant, warehouse, permission);
        db.lock(scope);
        return scope;
    }

    Map<String,Object> add(String table, Scope scope, Map<String,Object> fields) {
        fields.put("actor_id", db.actor());
        fields.put("correlation_id", db.correlation());
        return db.insert(table, scope, fields);
    }

    Map<String,Object> current(String table, Scope scope, long id, String version) {
        var row = db.find(table, scope, id);
        match(version, number(row, "version"));
        return row;
    }

    void audit(Scope scope, String action, String entity, Map<String,Object> before, Map<String,Object> after) {
        db.audit(action, entity, scope, before, after);
    }

    void event(Scope scope, String type, String aggregate, Map<String,Object> record) {
        event(scope, type, aggregate, number(record, "id"), record);
    }

    void event(Scope scope, String type, String aggregate, long id, Map<String,Object> record) {
        var payload = present(record);
        payload.put("schema_version", 1);
        payload.put("actor_id", Long.toString(db.actor()));
        db.event(type, aggregate, scope, id, payload);
    }

    void history(Scope scope, Map<String,Object> shipment, String action, String notes) {
        add("shipping.shipment_history", scope, v("shipment_id", shipment.get("id"), "action", action, "status", shipment.get("status"), "notes", notes));
        add("shipping.tracking_history", scope, v("shipment_id", shipment.get("id"), "event_code", action, "notes", notes));
    }

    void taskTransition(Scope scope,Map<String,Object> assignment,String action,String status,Long actor) {
        var before=db.find("task.work_task",scope,number(assignment,"task_id"));
        var after=db.revise("task.work_task",scope,before,v("status",status,"assigned_actor_id",actor));
        add("task.task_status_history",scope,v("task_id",after.get("id"),"status",status,"previous_status",before.get("status"),"action",action));
        audit(scope,action,"work_task",before,after);
    }

    Policy policy(Scope scope) {
        var outbound = db.one("SELECT * FROM config.outbound_policy_effective WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id",
                scope, Map.of(), "Outbound policy");
        var shipping = db.optional("SELECT * FROM shipping.policy WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id ORDER BY revision DESC LIMIT 1",
                scope, Map.of());
        return new Policy(shipping==null?0:number(shipping,"revision"), number(outbound,"revision"), ZoneId.of((String)outbound.get("time_zone")),
                shipping!=null && enabled(shipping,"allow_partial") && enabled(outbound,"allow_partial"),
                enabled(outbound,"require_route"), shipping==null || enabled(shipping,"require_seal"), shipping==null || enabled(shipping,"require_manifest"));
    }

    void activeCarrier(Scope scope, long carrier) {
        db.one("SELECT id FROM master.carrier_master WHERE tenant_id=:tenant_id AND id=:id AND status='ACTIVE' FOR SHARE",
                scope, v("id",carrier),"Active carrier");
    }

    Dock dock(Scope scope, Map<String,Object> load) {
        var appointment = db.find(APPOINTMENT, scope, number(load,"appointment_id"));
        var visit = db.find(VISIT, scope, number(load,"visit_id"));
        var trailer = db.find(TRAILER, scope, number(visit,"trailer_id"));
        if (!"OUTBOUND".equals(appointment.get("direction")) || !idMatches(appointment,"outbound_visit_id",number(visit,"id"))
                || !"ARRIVED".equals(appointment.get("status")) || !"ARRIVED".equals(visit.get("status"))
                || !enabled(trailer,"active") || !trailer.get("code").equals(appointment.get("trailer_reference"))
                || number(trailer,"carrier_id")!=number(load,"carrier_id")) throw conflict("The active trailer and dock must match the load.");
        requireDock(scope, number(appointment,"dock_location_id"));
        activeCarrier(scope, number(trailer,"carrier_id"));
        return new Dock(appointment,visit,trailer);
    }

    void requireDock(Scope scope, long location) {
        db.one("""
                SELECT id FROM config.location_profile WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND location_id=:id AND status='ACTIVE' AND kind='DOCK'
                """, scope, v("id",location),"Active dock");
    }

    List<Map<String,Object>> contents(Scope scope, long carton) {
        return db.rows("""
                SELECT c.*,p.wave_id,p.allocation_id,a.order_id,a.line_id,a.active AS commitment_item,a.reservation_id,
                       b.location_id,b.status AS stock_status,b.quantity AS stock_quantity,b.hold_id,b.reserved_quantity,
                       b.lpn_id,b.item_id,b.lot_code,i.hazmat,i.temperature_controlled,m.temperature_min,m.temperature_max,
                       r.status AS reservation_status,r.remaining_quantity,r.consumed_quantity,
                       outbound_line.min_shelf_life_days,outbound_line.lot_code AS required_lot,b.expiration_date,o.requested_ship_date
                FROM packing.effective_content c
                JOIN picking.effective_confirmation p ON p.id=c.pick_confirmation_id
                JOIN wave.allocation_result a ON a.id=p.allocation_id
                JOIN inventory.reservation r ON r.id=a.reservation_id
                JOIN inventory.position b ON b.id=c.balance_id
                JOIN master.item_master i ON i.id=b.item_id
                JOIN outbound.outbound_order_line outbound_line ON outbound_line.id=a.line_id
                JOIN outbound.outbound_order o ON o.id=a.order_id
                LEFT JOIN LATERAL (SELECT max(min_temp_c) AS temperature_min,min(max_temp_c) AS temperature_max
                    FROM master.item_storage_rule s WHERE s.tenant_id=c.tenant_id AND s.warehouse_id=c.warehouse_id
                       AND s.item_id=b.item_id AND s.status='ACTIVE') m ON true
                WHERE c.tenant_id=:tenant_id AND c.warehouse_id=:warehouse_id AND c.carton_id=:id ORDER BY c.id
                """,scope,v("id",carton));
    }

    boolean hasStage(Scope scope,long carton) {
        return db.count("""
                SELECT count(*) FROM packing.staging_assignment s JOIN packing.staging_confirmation c ON c.assignment_id=s.id
                WHERE s.tenant_id=:tenant_id AND s.warehouse_id=:warehouse_id AND s.carton_id=:id AND s.status='CONFIRMED'
                  AND c.quantity=s.quantity
                """,scope,v("id",carton))==1;
    }

    void stock(Scope scope, Map<String,Object> carton, List<Map<String,Object>> contents) {
        if (contents.isEmpty() || !hasStage(scope, number(carton,"id"))) throw conflict("Confirmed staging and carton contents are required.");
        for (var row : contents) {
            if (!enabled(row,"commitment_item") || number(row,"order_id")!=number(carton,"order_id")
                    || !idMatches(row,"lpn_id",number(carton,"lpn_id")) || !idMatches(row,"location_id",number(carton,"location_id"))
                    || !"OUTBOUND".equals(row.get("stock_status")) || row.get("hold_id")!=null
                    || decimal(row,"reserved_quantity").signum()!=0 || decimal(row,"quantity").compareTo(decimal(row,"stock_quantity"))!=0
                    || decimal(row,"consumed_quantity").compareTo(decimal(row,"quantity"))<0) {
                throw conflict("Carton inventory or allocation no longer matches its confirmed stock.");
            }
            if (db.count("""
                    SELECT count(*) FROM wave.order_commitment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND
                       wave_id=:wave AND order_id=:order AND active
                    """,scope,v("wave",row.get("wave_id"),"order",row.get("order_id")))!=1) {
                throw conflict("The matched order commitment must be active.");
            }
        }
    }

    void checkSchedule(Policy policy, Map<String,Object> shipment) {
        if (number(shipment,"policy_revision")!=policy.revision || number(shipment,"outbound_revision")!=policy.outboundRevision) {
            throw conflict("Shipping policy changed after planning. Replan the shipment.");
        }
        var time = Instant.now();
        if (time.isBefore(instant(shipment.get("starts_at"))) || !time.isBefore(instant(shipment.get("ends_at")))) {
            throw conflict("The warehouse-local shipping window is closed.");
        }
    }

    static boolean enabled(Map<String,Object> row,String key) { return Boolean.TRUE.equals(row.get(key)); }
    static boolean idMatches(Map<String,Object> row,String column,long value) { return row.get(column)!=null && number(row,column)==value; }
    static void status(Map<String,Object> row,String expected) {
        if (!expected.equals(row.get("status"))) throw conflict("This operation requires status " + expected + ".");
    }
    static String code(String value) {
        if (value==null || !value.strip().matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,79}")) throw invalid("Supply a valid shipping operation code.");
        return value.strip().toUpperCase(Locale.ROOT);
    }
    static OffsetDateTime now() { return OffsetDateTime.now(ZoneOffset.UTC); }
    static Instant instant(Object value) {
        if (value instanceof java.sql.Timestamp timestamp) return timestamp.toInstant();
        if (value instanceof OffsetDateTime time) return time.toInstant();
        return (Instant)value;
    }
    static LocalDate date(Object value) {
        return value instanceof java.sql.Date sqlDate ? sqlDate.toLocalDate() : (LocalDate)value;
    }
    static BigDecimal volume(Map<String,Object> box) {
        return decimal(box,"measured_length_mm").multiply(decimal(box,"measured_width_mm")).multiply(decimal(box,"measured_height_mm"));
    }
}
