package com.warehouseos.execution;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Objects;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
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
class StagingExecution {
    static final String ASSIGNMENT = "packing.staging_assignment";
    private final ExecutionData data;
    private final PackingData packing;
    private final ExecutionLocations locations;
    private final InventoryLedger ledger;

    record Assignment(@NotNull @Positive Long cartonId, @NotNull @Positive Long destinationLocationId) {}
    record Scan(@NotBlank @Size(max=80) String carton, @NotBlank @Size(max=80) String destination) {}

    StagingExecution(PackingData packing, ExecutionLocations locations, InventoryLedger ledger) {
        this.packing = packing;
        this.data = packing.data;
        this.locations = locations;
        this.ledger = ledger;
    }

    @Transactional
    public JsonNode assign(long tenant, long warehouse, String version, String key, Assignment input) {
        var scope = data.lock(tenant, warehouse, STAGE);
        return data.db.replay(scope, "STAGE_ASSIGN", key, input, () -> {
            var carton = packing.carton(scope, input.cartonId(), version);
            if (!"SEALED".equals(carton.get("status"))) throw conflict("Seal the carton before reserving staging.");
            if (data.db.count("""
                    SELECT count(*) FROM packing.staging_assignment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                      AND carton_id=:id AND status IN ('ASSIGNED','CONFIRMED')
                    """, scope, v("id", input.cartonId()))>0) throw conflict("The carton already has a staging assignment.");
            BigDecimal quantity = packing.packedUnits(scope, input.cartonId());
            validate(scope, carton, input.destinationLocationId(), null, quantity);
            var after = data.add(ASSIGNMENT, scope, v("carton_id", carton.get("id"), "source_location_id", carton.get("location_id"),
                    "destination_location_id", input.destinationLocationId(), "carton_version", carton.get("version"), "quantity", quantity));
            data.db.audit("ASSIGN", "staging_assignment", scope, null, after);
            packing.history(scope, carton, "ASSIGN_STAGE", null);
            return after;
        });
    }

    @Transactional
    public JsonNode confirm(long tenant, long warehouse, long id, String version, String key, Scan input) {
        var scope = data.lock(tenant, warehouse, STAGE);
        return data.db.replay(scope, "STAGE_CONFIRM", key, v("id", id, "scan", input), () -> {
            var request = open(scope, id, version);
            long destination = number(request, "destination_location_id");
            var carton = data.db.find(CARTON, scope, number(request, "carton_id"));
            if (!"SEALED".equals(carton.get("status")) || number(carton, "version")!=number(request, "carton_version")
                    || number(request, "source_location_id")!=number(carton, "location_id")) {
                throw conflict("The sealed carton changed after staging was assigned.");
            }
            var lpn = data.db.find("inventory.inventory_lpn", scope, number(carton, "lpn_id"));
            String scanned = code(input.carton());
            var target = locations.require(scope, destination, "STAGING");
            if (!(scanned.equals(lpn.get("code")) || scanned.equals("C-" + carton.get("id")))
                    || !code(input.destination()).equals(target.get("location_code"))) {
                throw invalid("Scan the assigned carton and staging location.");
            }
            var quantity = decimal(request, "quantity");
            validate(scope, carton, destination, id, quantity);
            for (var row : packing.contents(scope, number(carton, "id"))) {
                long balance = number(row, "balance_id");
                var stock = data.db.find("inventory.position", scope, balance);
                if (number(stock, "lpn_id")!=number(carton, "lpn_id") || number(stock, "location_id")!=number(carton, "location_id")
                        || decimal(stock, "quantity").compareTo(decimal(row, "quantity"))!=0) throw conflict("Carton stock differs from its packed contents.");
                ledger.stageOutbound(scope, balance, destination, id);
            }
            var proof = data.add("packing.staging_confirmation", scope, v("assignment_id", id, "quantity", quantity));
            var staged = data.db.revise(CARTON, scope, carton, v("status", "STAGED", "location_id", destination));
            var after = data.db.revise(ASSIGNMENT, scope, request, v("status", "CONFIRMED"));
            data.db.audit("CONFIRM", "staging_confirmation", scope, null, proof);
            data.db.audit("CONFIRM", "staging_assignment", scope, request, after);
            data.db.audit("STAGE", "carton", scope, carton, staged);
            packing.history(scope, staged, "STAGE", null);
            data.event(scope, "carton.staged", "carton", staged);
            var progress = data.db.one("""
                    SELECT progress.* FROM wave.execution_progress progress JOIN wave.order_commitment c ON c.wave_id=progress.id
                    WHERE progress.tenant_id=:tenant_id AND progress.warehouse_id=:warehouse_id AND c.order_id=:order AND c.active
                    """, scope, v("order", carton.get("order_id")), "Wave execution progress");
            data.event(scope, "wave.execution.progressed", "wave", progress);
            return after;
        });
    }

    @Transactional
    public JsonNode cancel(long tenant, long warehouse, long id, String version, String key, PackingExecution.Reason input) {
        var scope = data.lock(tenant, warehouse, STAGE);
        return data.db.replay(scope, "STAGE_CANCEL", key, v("id", id, "reason", input), () -> {
            var request = open(scope, id, version);
            var carton = data.db.find(CARTON, scope, number(request, "carton_id"));
            var after = data.db.revise(ASSIGNMENT, scope, request, v("status", "CANCELLED"));
            data.db.audit("CANCEL", "staging_assignment", scope, request, after);
            packing.history(scope, carton, "CANCEL_STAGE", input.reason().strip());
            return after;
        });
    }

    private Map<String,Object> open(Scope scope, long id, String version) {
        var assignment = data.db.find(ASSIGNMENT, scope, id);
        match(version, number(assignment, "version"));
        if (!"ASSIGNED".equals(assignment.get("status"))) throw conflict("The staging assignment is no longer open.");
        return assignment;
    }

    private void validate(Scope scope, Map<String,Object> carton, long destination, Long ignored, BigDecimal quantity) {
        var target = locations.require(scope, destination, "STAGING");
        var route = data.db.one("""
                SELECT o.id,address.destination_code,r.route_code FROM outbound.outbound_order o
                JOIN wave.order_commitment c ON c.order_id=o.id AND c.active
                JOIN wave.wave_header w ON w.id=c.wave_id AND w.status='RELEASED'
                LEFT JOIN LATERAL (SELECT * FROM outbound.order_address a WHERE a.order_id=o.id ORDER BY a.order_version DESC LIMIT 1) address ON true
                LEFT JOIN outbound.order_route r ON r.order_id=o.id AND r.order_version=address.order_version
                WHERE o.tenant_id=:tenant_id AND o.warehouse_id=:warehouse_id AND o.id=:order
                """, scope, v("order", carton.get("order_id")), "Released order routing");
        if (target.get("route_code")!=null && !Objects.equals(target.get("route_code"), route.get("route_code"))
                || target.get("destination_code")!=null && !Objects.equals(target.get("destination_code"), route.get("destination_code"))) {
            throw conflict("The staging location does not match this order route or destination.");
        }
        long cartonId = number(carton, "id");
        var contents = packing.contents(scope, cartonId);
        if (quantity.signum()<=0 || quantity.compareTo(contents.stream().map(row -> decimal(row,"quantity")).reduce(BigDecimal.ZERO,BigDecimal::add))!=0) {
            throw conflict("Staged quantity must match the verified packed quantity.");
        }
        for (var row : contents) {
            var position = data.db.find("inventory.position", scope, number(row, "balance_id"));
            locations.capacity(scope, target, number(position, "item_id"), decimal(row, "quantity"));
        }
        if (locations.units(scope, destination).add(locations.stagedCapacity(scope, destination, ignored)).add(quantity)
                .compareTo(decimal(target, "capacity"))>0) throw conflict("The staging destination has insufficient unreserved capacity.");
    }
}
