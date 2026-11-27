package com.warehouseos.execution;

import java.math.BigDecimal;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inventory.InventoryLedger;
import static com.warehouseos.execution.ExecutionData.*;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class ExecutionLocations {
    static final String LOCATION = "task.execution_location";
    private final ExecutionData data;
    private final InventoryLedger ledger;

    record Location(@NotBlank @Pattern(regexp="PICK_BUFFER|PACK_STATION|STAGING") String kind,
                    @NotNull @Positive @Digits(integer=18,fraction=6) BigDecimal capacity, @NotNull Boolean hazmatAllowed,
                    @Size(max=60) String routeCode, @Size(max=60) String destinationCode, @NotNull Boolean active) {}

    ExecutionLocations(ExecutionData data, InventoryLedger ledger) {
        this.data = data;
        this.ledger = ledger;
    }

    @Transactional
    public Map<String, Object> configure(long tenant, long warehouse, long id, String version, Location input) {
        var scope = data.lock(tenant, warehouse, CONFIGURE);
        data.db.one("SELECT id FROM facility.location_master WHERE warehouse_id=:warehouse_id AND id=:id",
                scope, v("id", id), "Warehouse location");
        if (data.db.count("""
                SELECT count(*) FROM config.location_profile WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND location_id=:id AND status='ACTIVE'
                """, scope, v("id", id))>0) throw conflict("Configure a separate location for outbound execution.");
        var before = data.db.optional("SELECT * FROM " + LOCATION
                + " WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND location_id=:id", scope, v("id", id));
        match(version, before == null ? 0 : number(before, "version"));
        if (before != null && !input.kind().equals(before.get("kind"))) throw conflict("The type of an execution location is fixed.");
        if (!"STAGING".equals(input.kind()) && (input.routeCode() != null || input.destinationCode() != null)) {
            throw invalid("Route or destination restrictions apply only to staging locations.");
        }
        var load = units(scope, id).add("STAGING".equals(input.kind()) ? stagedCapacity(scope, id, null) : BigDecimal.ZERO);
        if (before!=null && "STAGING".equals(input.kind()) && stagedCapacity(scope, id, null).signum()>0
                && (!java.util.Objects.equals(before.get("route_code"), input.routeCode()==null?null:code(input.routeCode()))
                    || !java.util.Objects.equals(before.get("destination_code"), input.destinationCode()==null?null:code(input.destinationCode()))
                    || !java.util.Objects.equals(before.get("hazmat_allowed"), input.hazmatAllowed()))) {
            throw conflict("Resolve assigned cartons before changing staging compatibility.");
        }
        if (input.capacity().compareTo(load)<0 || !input.active() && load.signum()>0) {
            throw conflict("Existing stock or capacity commitments prevent this location change.");
        }
        var fields = v("capacity", input.capacity(), "hazmat_allowed", input.hazmatAllowed(), "active", input.active(),
                "route_code", input.routeCode() == null ? null : code(input.routeCode()),
                "destination_code", input.destinationCode() == null ? null : code(input.destinationCode()));
        Map<String,Object> after;
        if (before == null) {
            fields.put("kind", input.kind());
            fields.put("location_id", id);
            after = data.add(LOCATION, scope, fields);
        } else {
            after = data.db.revise(LOCATION, scope, before, fields);
        }
        data.db.audit("CONFIGURE", "execution_location", scope, before, after);
        return present(after);
    }

    Map<String, Object> require(Scope scope, long id, String kind) {
        var location = data.db.one("""
                SELECT a.*,l.code AS location_code FROM task.execution_location a JOIN facility.location_master l ON l.id=a.location_id
                WHERE a.tenant_id=:tenant_id AND a.warehouse_id=:warehouse_id AND a.location_id=:id AND a.kind=:kind AND a.active
                """, scope, v("id", id, "kind", kind), "Active execution location");
        ledger.unlocked(scope, id, null);
        return location;
    }

    void capacity(Scope scope, Map<String,Object> location, long item, BigDecimal quantity) {
        long id = number(location, "location_id");
        var active = ledger.requireActiveItem(scope, item);
        if (Boolean.TRUE.equals(active.get("hazmat")) && !Boolean.TRUE.equals(location.get("hazmat_allowed"))) {
            throw conflict("The destination does not allow this hazardous item.");
        }
        if (units(scope, id).add(quantity).compareTo(decimal(location, "capacity"))>0) {
            throw conflict("The destination has insufficient unit capacity.");
        }
    }

    BigDecimal units(Scope scope, long location) {
        return decimal(data.db.one("""
                SELECT COALESCE(sum(quantity),0) AS quantity FROM inventory.inventory_balance
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND location_id=:id
                """, scope, v("id", location), "Location occupancy"), "quantity");
    }

    BigDecimal stagedCapacity(Scope scope, long location, Long ignored) {
        return decimal(data.db.one("""
                SELECT COALESCE(sum(quantity),0) AS quantity FROM packing.staging_assignment
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND destination_location_id=:id AND status='ASSIGNED'
                   AND id IS DISTINCT FROM CAST(:ignored AS bigint)
                """, scope, v("id", location, "ignored", ignored), "Reserved staging capacity"), "quantity");
    }
}
