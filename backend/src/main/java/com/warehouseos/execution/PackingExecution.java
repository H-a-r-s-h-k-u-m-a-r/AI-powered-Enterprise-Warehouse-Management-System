package com.warehouseos.execution;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inventory.InventoryLedger;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.execution.ExecutionData.*;
import static com.warehouseos.execution.PackingData.*;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class PackingExecution {
    private final PackingData packing;
    private final ExecutionData data;
    private final ExecutionLocations locations;
    private final InventoryLedger ledger;
    private final Cartonization cartonization;
    private final PickExecution picking;

    record Session(@NotNull @Positive Long stationLocationId, @NotNull @Positive Long orderId) {}
    record Carton(@NotBlank @Size(max=80) String code, @NotNull @Positive Long sessionId, @NotNull @Positive Long cartonTypeId,
                  @Size(max=500) String manualReason) {}
    record Scan(@NotNull @Positive Long pickConfirmationId, @NotBlank @Size(max=80) String tote,
                @NotBlank @Size(max=80) String item, @NotNull @Positive @Digits(integer=18,fraction=6) BigDecimal quantity,
                @NotBlank @Pattern(regexp="EACH|CASE|PALLET") String packaging, @Size(max=1000) List<@NotBlank @Size(max=80) String> serials) {}
    record Seal(@NotBlank @Size(max=80) String seal,
                @NotNull @Positive @Digits(integer=12,fraction=6) BigDecimal weightG,
                @NotNull @Positive @Digits(integer=12,fraction=6) BigDecimal lengthMm,
                @NotNull @Positive @Digits(integer=12,fraction=6) BigDecimal widthMm,
                @NotNull @Positive @Digits(integer=12,fraction=6) BigDecimal heightMm) {}
    record Reason(@NotBlank @Size(max=500) String reason) {}
    record Reverse(@NotBlank @Size(max=500) String reason, @Size(max=1000) List<@NotBlank @Size(max=80) String> serials) {}

    PackingExecution(PackingData packing, ExecutionLocations locations, InventoryLedger ledger, Cartonization cartonization,
            PickExecution picking) {
        this.packing = packing;
        this.data = packing.data;
        this.locations = locations;
        this.ledger = ledger;
        this.cartonization = cartonization;
        this.picking = picking;
    }

    @Transactional
    public JsonNode start(long tenant, long warehouse, String key, Session input) {
        var scope = data.lock(tenant, warehouse, PACK);
        return data.db.replay(scope, "PACK_START", key, input, () -> {
            locations.require(scope, input.stationLocationId(), "PACK_STATION");
            if (data.db.count("""
                    SELECT count(*) FROM picking.confirmation p JOIN wave.allocation_result a ON a.id=p.allocation_id
                    JOIN wave.wave_header w ON w.id=a.wave_id
                    WHERE p.tenant_id=:tenant_id AND p.warehouse_id=:warehouse_id AND a.order_id=:order AND a.active AND w.status='RELEASED'
                    """, scope, v("order", input.orderId()))==0) throw conflict("The order needs confirmed picking before a packing session.");
            var session = data.add(SESSION, scope, v("station_location_id", input.stationLocationId(), "order_id", input.orderId()));
            data.db.audit("START", "packing_session", scope, null, session);
            data.event(scope, "packing.started", "packing_session", session);
            return session;
        });
    }

    @Transactional
    public Map<String,Object> finish(long tenant, long warehouse, long id, String version) {
        var scope = data.lock(tenant, warehouse, PACK);
        var session = packing.session(scope, id, true);
        match(version, number(session, "version"));
        if (data.db.count("""
                SELECT count(*) FROM packing.carton WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND session_id=:id AND status='OPEN'
                """, scope, v("id", id))!=0) throw conflict("Seal all cartons before closing the session.");
        var after = data.db.revise(SESSION, scope, session, v("status", "CLOSED"));
        data.db.audit("CLOSE", "packing_session", scope, session, after);
        return present(after);
    }

    @Transactional
    public JsonNode carton(long tenant, long warehouse, String key, Carton input) {
        var scope = data.lock(tenant, warehouse, PACK);
        return data.db.replay(scope, "PACK_CARTON", key, input, () -> {
            var session = packing.session(scope, input.sessionId(), true);
            var type = data.db.find(TYPE, scope, input.cartonTypeId());
            if (!Boolean.TRUE.equals(type.get("active"))) throw invalid("Choose an active carton type.");
            String manual = input.manualReason()==null || input.manualReason().isBlank()?null:input.manualReason().strip();
            if (manual != null && !data.db.can(scope, "execution.manual_pack")) throw new AccessDeniedException("Manual carton decisions require approval.");
            var lpn = ledger.newLpn(scope, code(input.code()), "CARTON");
            var carton = data.add(CARTON, scope, v("session_id", input.sessionId(), "order_id", session.get("order_id"),
                    "lpn_id", lpn.get("id"), "carton_type_id", type.get("id"), "carton_type_version", type.get("version"),
                    "location_id", session.get("station_location_id"), "manual_reason", manual));
            packing.history(scope, carton, "CREATE", manual);
            data.db.audit("CREATE", "carton", scope, null, carton);
            data.event(scope, "carton.created", "carton", carton);
            carton.put("code", lpn.get("code"));
            return carton;
        });
    }

    @Transactional
    public JsonNode pack(long tenant, long warehouse, long id, String version, String key, Scan scan) {
        var scope = data.lock(tenant, warehouse, PACK);
        return data.db.replay(scope, "PACK_CONFIRM", key, v("carton", id, "scan", scan), () -> {
            var carton = open(scope, id, version, true);
            var picked = packing.picked(scope, scan.pickConfirmationId(), number(carton, "order_id"));
            if (!code(scan.tote()).equals(picked.get("tote_code")) || !"OPEN".equals(picked.get("tote_status"))) {
                throw invalid("Scan the open tote that holds the confirmed pick.");
            }
            String item = code(scan.item());
            picking.verifyItem(scope, number(picked, "item_id"), (String) picked.get("item_code"), item);
            if (scan.quantity().compareTo(decimal(picked, "available"))>0) throw conflict("Packing exceeds the confirmed unpacked quantity.");
            var pieces = pieces(scope, carton);
            pieces.add(cartonization.piece(scope, picked, scan.quantity(), scan.packaging()));
            validateFit(scope, carton, pieces);
            long location = number(carton, "location_id");
            var station = locations.require(scope, location, "PACK_STATION");
            locations.capacity(scope, station, number(picked, "item_id"), scan.quantity());
            var target = ledger.packOutbound(scope, number(picked, "destination_balance_id"), location,
                    number(carton, "lpn_id"), scan.quantity(), scan.serials(), id);
            var content = data.add(CONTENT, scope, v("carton_id", id, "pick_confirmation_id", scan.pickConfirmationId(), "balance_id", target.get("id"),
                    "quantity", scan.quantity(), "packaging", scan.packaging(), "scanned_item", item));
            updateFulfillment(scope, picked, content, false);
            var after = data.db.revise(CARTON, scope, carton, v("status", "OPEN"));
            data.db.audit("PACK", "carton_content", scope, null, content);
            data.db.audit("PACK", "carton", scope, carton, after);
            packing.history(scope, after, "PACK", null);
            data.event(scope, "carton.packed", "carton_content", content);
            content.put("carton_version", after.get("version"));
            return content;
        });
    }

    @Transactional
    public JsonNode reverse(long tenant, long warehouse, long id, long contentId, String version, String key, Reverse input) {
        var scope = data.lock(tenant, warehouse, REOPEN);
        return data.db.replay(scope, "PACK_REVERSE", key, v("carton", id, "content", contentId, "reverse", input), () -> {
            var carton = open(scope, id, version, false);
            var content = data.db.find(CURRENT, scope, contentId);
            if (number(content, "carton_id")!=id) throw invalid("Choose an active content record from this carton.");
            var picked = packing.picked(scope, number(content, "pick_confirmation_id"), number(carton, "order_id"));
            if (!"OPEN".equals(picked.get("tote_status"))) throw conflict("The original pick tote is closed.");
            var original = data.db.find("inventory.inventory_balance", scope, number(picked, "destination_balance_id"));
            var buffer = locations.require(scope, number(original, "location_id"), "PICK_BUFFER");
            locations.capacity(scope, buffer, number(picked, "item_id"), decimal(content, "quantity"));
            ledger.unpackOutbound(scope, number(content, "balance_id"), number(picked, "destination_balance_id"),
                    decimal(content, "quantity"), input.serials(), id);
            var reversal = data.add("packing.reversal", scope, v("content_id", contentId, "reason", input.reason().strip()));
            updateFulfillment(scope, picked, content, true);
            var after = data.db.revise(CARTON, scope, carton, v("status", "OPEN"));
            data.db.audit("REVERSE", "packing_reversal", scope, null, reversal);
            data.db.audit("UNPACK", "carton", scope, carton, after);
            packing.history(scope, after, "UNPACK", input.reason().strip());
            return after;
        });
    }

    @Transactional
    public JsonNode seal(long tenant, long warehouse, long id, String version, String key, Seal input) {
        var scope = data.lock(tenant, warehouse, PACK);
        return data.db.replay(scope, "PACK_SEAL", key, v("carton", id, "seal", input), () -> {
            var carton = open(scope, id, version, true);
            var content = packing.contents(scope, id);
            if (content.isEmpty()) throw conflict("Pack and verify at least one item before sealing the carton.");
            for (var row : content) {
                var stock = data.db.find("inventory.position", scope, number(row, "balance_id"));
                if (!"OUTBOUND".equals(stock.get("status")) || stock.get("hold_id")!=null
                        || number(stock, "lpn_id")!=number(carton, "lpn_id") || number(stock, "location_id")!=number(carton, "location_id")
                        || decimal(stock, "quantity").compareTo(decimal(row, "quantity"))!=0) {
                    throw conflict("Carton contents no longer match verified stock.");
                }
            }
            var fit = validateFit(scope, carton, pieces(scope, carton));
            var type = data.db.find(TYPE, scope, number(carton, "carton_type_id"));
            if (input.weightG().compareTo(decimal(type, "max_gross_g"))>0 || input.weightG().compareTo(fit.gross())<0
                    || input.lengthMm().compareTo(decimal(type, "length_mm"))<0 || input.widthMm().compareTo(decimal(type, "width_mm"))<0
                    || input.heightMm().compareTo(decimal(type, "height_mm"))<0) {
                throw invalid("Recorded gross weight or external dimensions are inconsistent with the carton and contents.");
            }
            var after = data.db.revise(CARTON, scope, carton, v("status", "SEALED", "seal_code", code(input.seal()),
                    "measured_weight_g", input.weightG(), "measured_length_mm", input.lengthMm(),
                    "measured_width_mm", input.widthMm(), "measured_height_mm", input.heightMm()));
            return lifecycle(scope, carton, after, "SEAL", "carton.closed", null);
        });
    }

    @Transactional
    public JsonNode reopen(long tenant, long warehouse, long id, String version, String key, Reason input) {
        var scope = data.lock(tenant, warehouse, REOPEN);
        return data.db.replay(scope, "PACK_REOPEN", key, v("carton", id, "reason", input), () -> {
            var carton = packing.carton(scope, id, version);
            if (!"SEALED".equals(carton.get("status"))) throw conflict("Only a sealed carton still at packing can be reopened.");
            if (data.db.count("""
                    SELECT count(*) FROM packing.staging_assignment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                      AND carton_id=:id AND status='ASSIGNED'
                    """, scope, v("id", id))>0) throw conflict("Cancel the staging assignment before reopening.");
            var session = data.db.find(SESSION, scope, number(carton, "session_id"));
            if ("CLOSED".equals(session.get("status"))) {
                locations.require(scope, number(session, "station_location_id"), "PACK_STATION");
                var restarted = data.db.revise(SESSION, scope, session, v("status", "OPEN"));
                data.db.audit("REOPEN", "packing_session", scope, session, restarted);
            }
            var after = data.db.revise(CARTON, scope, carton, v("status", "OPEN", "seal_code", null,
                    "measured_weight_g", null, "measured_length_mm", null, "measured_width_mm", null, "measured_height_mm", null));
            return lifecycle(scope, carton, after, "REOPEN", "carton.reopened", input.reason().strip());
        });
    }

    @Transactional
    public Map<String,Object> incident(long tenant, long warehouse, long id, String version, ExecutionTasks.Incident input) {
        var scope = data.lock(tenant, warehouse, PACK);
        var carton = open(scope, id, version, true);
        var value = data.add("packing.exception", scope, v("carton_id", id, "code", code(input.code()), "description", input.description().strip()));
        data.db.audit("REPORT", "packing_exception", scope, null, value);
        packing.history(scope, carton, "EXCEPTION", input.description().strip());
        return present(value);
    }

    private Map<String,Object> open(Scope scope, long id, String version, boolean worker) {
        var carton = packing.carton(scope, id, version);
        if (!"OPEN".equals(carton.get("status"))) throw conflict("Use an open carton.");
        packing.session(scope, number(carton, "session_id"), worker);
        return carton;
    }

    private ArrayList<Cartonization.Piece> pieces(Scope scope, Map<String,Object> carton) {
        var answer = new ArrayList<Cartonization.Piece>();
        for (var content : packing.contents(scope, number(carton, "id"))) {
            var pick = packing.picked(scope, number(content, "pick_confirmation_id"), number(carton, "order_id"));
            answer.add(cartonization.piece(scope, pick, decimal(content, "quantity"), (String) content.get("packaging")));
        }
        return answer;
    }

    private Cartonization.Verdict validateFit(Scope scope, Map<String,Object> carton, List<Cartonization.Piece> pieces) {
        var type = data.db.find(TYPE, scope, number(carton, "carton_type_id"));
        if (number(carton, "carton_type_version")!=number(type, "version")) throw conflict("The carton specification changed.");
        var verdict = Cartonization.fit(type, pieces);
        if ("FIT".equals(verdict.reason())) return verdict;
        if ("MISSING_ITEM_GEOMETRY".equals(verdict.reason()) && carton.get("manual_reason")!=null) return verdict;
        throw conflict("Cartonization rejected these contents (" + verdict.reason() + ").");
    }

    private void updateFulfillment(Scope scope, Map<String,Object> picked, Map<String,Object> content, boolean reverse) {
        var before = picking.fulfillment(scope, number(picked, "line_id"));
        long id = data.db.count("SELECT packing.apply_content(:tenant_id,:warehouse_id,:id,:reverse)",
                scope, v("id", content.get("id"), "reverse", reverse));
        var after = data.db.find("outbound.order_fulfillment", scope, id);
        data.db.audit(reverse ? "UNPACK" : "PACK", "outbound_fulfillment", scope, before, after);
        picking.waveProgress(scope, number(picked, "allocation_wave_id"), reverse ? "UNPACK" : "PACK", after);
    }

    private Map<String,Object> lifecycle(Scope scope, Map<String,Object> before, Map<String,Object> after, String action, String event, String notes) {
        packing.history(scope, after, action, notes);
        data.db.audit(action, "carton", scope, before, after);
        data.event(scope, event, "carton", after);
        return after;
    }
}
