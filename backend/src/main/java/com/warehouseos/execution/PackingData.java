package com.warehouseos.execution;

import java.math.BigDecimal;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import com.warehouseos.iam.Scope;
import static com.warehouseos.inbound.OpsDatabase.*;

@Component
@Profile("local")
class PackingData {
    static final String SESSION = "packing.station_session";
    static final String TYPE = "packing.carton_type";
    static final String CARTON = "packing.carton";
    static final String CONTENT = "packing.carton_content";
    static final String CURRENT = "packing.effective_content";
    final ExecutionData data;

    PackingData(ExecutionData data) {
        this.data = data;
    }

    Map<String,Object> session(Scope scope, long id, boolean worker) {
        var session = data.db.find(SESSION, scope, id);
        if (!"OPEN".equals(session.get("status"))) throw conflict("The packing session is closed.");
        if (worker && number(session, "actor_id")!=data.db.actor()) throw new AccessDeniedException("Use your assigned packing session.");
        return session;
    }

    Map<String,Object> carton(Scope scope, long id, String expected) {
        var carton = data.db.find(CARTON, scope, id);
        match(expected, number(carton, "version"));
        return carton;
    }

    Map<String,Object> picked(Scope scope, long id, long order) {
        return data.db.one("""
                SELECT p.*,a.wave_id AS allocation_wave_id,a.order_id,a.line_id,a.active,d.item_id,l.code AS tote_code,
                       i.code AS item_code,i.hazmat,c.status AS tote_status,
                       p.quantity-COALESCE((SELECT sum(q.quantity) FROM packing.effective_content q WHERE q.pick_confirmation_id=p.id),0) AS available
                FROM picking.effective_confirmation p JOIN wave.allocation_result a ON a.id=p.allocation_id AND a.active
                JOIN picking.container c ON c.id=p.container_id AND c.order_id=a.order_id
                JOIN inventory.inventory_lpn l ON l.id=c.lpn_id
                JOIN inventory.inventory_balance stock ON stock.id=p.destination_balance_id
                JOIN inventory.lpn_detail d ON d.id=stock.detail_id JOIN master.item_master i ON i.id=d.item_id
                WHERE p.tenant_id=:tenant_id AND p.warehouse_id=:warehouse_id AND p.id=:id AND a.order_id=:order
                """, scope, v("id", id, "order", order), "Confirmed pick for the session order");
    }

    java.util.List<Map<String,Object>> contents(Scope scope, long carton) {
        return data.db.rows("""
                SELECT * FROM packing.effective_content WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND carton_id=:id ORDER BY id
                """, scope, v("id", carton));
    }

    BigDecimal packedUnits(Scope scope, long carton) {
        return contents(scope, carton).stream().map(row -> decimal(row, "quantity")).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    void history(Scope scope, Map<String,Object> carton, String action, String notes) {
        data.add("packing.carton_history", scope,
                v("carton_id", carton.get("id"), "action", action, "status", carton.get("status"), "notes", notes));
    }
}
