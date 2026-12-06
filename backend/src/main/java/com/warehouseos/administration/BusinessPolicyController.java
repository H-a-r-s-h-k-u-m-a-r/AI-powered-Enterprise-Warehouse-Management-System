package com.warehouseos.administration;

import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.inbound.OpsDatabase;
import com.warehouseos.wave.WaveSettings;

import static com.warehouseos.inbound.OpsDatabase.v;
import static com.warehouseos.inbound.OpsDatabase.invalid;

@RestController
@Profile("local")
@RequestMapping("/api/v1/administration/tenants/{tenant}/warehouses/{warehouse}/policies")
public class BusinessPolicyController {
    public enum Family {
        RECEIVING("config.receiving_policy", "inbound.read", "revision", "", ""),
        PUTAWAY("putaway.putaway_strategy", "putaway.read", "revision", "", "p.status='ACTIVE'"),
        INVENTORY("inventory.inventory_policy", "inventory.read", "revision", "", ""),
        OUTBOUND("config.outbound_policy", "outbound.read", "revision", "", ""),
        ALLOCATION("wave.allocation_strategy", "wave.read", "revision", "code", ""),
        WAVE_RELEASE("wave.release_policy", "wave.read", "revision", "code", ""),
        REPLENISHMENT("wave.release_policy", "wave.read", "revision", "code", ""),
        PICKING("wave.pick_location", "execution.read", "revision", "location_id", ""),
        SHIPPING("shipping.policy", "shipping.read", "revision", "", ""),
        AUTOMATION("automation.adapter_configuration", "automation.read", "revision", "controller_id", "");

        final String relation;
        final String permission;
        final String revision;
        final String key;
        final String state;

        Family(String relation, String permission, String revision, String key, String state) {
            this.relation = relation;
            this.permission = permission;
            this.revision = revision;
            this.key = key;
            this.state = state;
        }

        public String permission() { return permission; }

        String currentPredicate() {
            if (!state.isEmpty()) return state;
            String sameKey = key.isEmpty() ? "" : " AND later." + key + "=p." + key;
            return "NOT EXISTS (SELECT 1 FROM " + relation + " later WHERE "
                    + "later.tenant_id=p.tenant_id AND later.warehouse_id=p.warehouse_id" + sameKey
                    + " AND later." + revision + ">p." + revision + ")";
        }
    }

    private final OpsDatabase db;

    BusinessPolicyController(OpsDatabase db) { this.db = db; }

    @GetMapping
    @Transactional(readOnly = true)
    public List<Family> catalog(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse) {
        var scope = db.scope(tenant, warehouse, EnterpriseSettings.READ);
        return java.util.Arrays.stream(Family.values()).filter(family -> db.can(scope, family.permission)).toList();
    }

    @GetMapping("/PUTAWAY/{id}/rules")
    @Transactional(readOnly = true)
    public List<Map<String,Object>> putawayRules(@PathVariable @Positive long tenant,
            @PathVariable @Positive long warehouse, @PathVariable @Positive long id) {
        db.scope(tenant, warehouse, EnterpriseSettings.READ);
        var scope = db.scope(tenant, warehouse, Family.PUTAWAY.permission);
        db.find(Family.PUTAWAY.relation, scope, id);
        return db.rows("""
                SELECT zone_id,priority FROM putaway.putaway_rule
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND strategy_id=:id AND status='ACTIVE'
                ORDER BY priority,id LIMIT 100
                """, scope, v("id", id)).stream().map(OpsDatabase::present).toList();
    }

    @GetMapping("/{family}")
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String,Object> history(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
                                     @PathVariable Family family, @RequestParam(required = false) @Size(max = 60) String code,
                                     @Valid @ModelAttribute CatalogPagination pagination) {
        db.scope(tenant, warehouse, EnterpriseSettings.READ);
        var scope = db.scope(tenant, warehouse, family.permission);
        var page = pagination.toPageRequest();
        String scoped = " WHERE p.tenant_id=:tenant_id AND p.warehouse_id=:warehouse_id";
        Object key = null;
        if (code != null) {
            if (family.key.isEmpty()) throw invalid("This policy does not use a policy key.");
            key = "code".equals(family.key) ? WaveSettings.policyCode(code) : PolicyDrafts.resourceId(code);
            scoped += " AND p." + family.key + "=:code";
        }
        var parameters = v("size",page.getPageSize(),"offset",page.getOffset(),"code",key);
        // Only policy relations chosen by the enum above are exposed. Controller service credentials live elsewhere.
        var rows = db.rows("SELECT p.*, " + family.currentPredicate() + " AS current_revision FROM " + family.relation
                + " p" + scoped + " ORDER BY p.id DESC LIMIT :size OFFSET :offset", scope, parameters).stream().map(row -> {
                    var result = OpsDatabase.present(row);
                    result.put("policy_family", family.name());
                    return result;
                }).toList();
        long total = db.count("SELECT count(*) FROM " + family.relation + " p" + scoped, scope, parameters);
        return v("items",rows,"totalElements",total,"page",page.getPageNumber(),"size",page.getPageSize());
    }
}
