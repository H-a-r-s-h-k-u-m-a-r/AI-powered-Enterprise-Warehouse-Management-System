package com.warehouseos.administration;

import java.time.OffsetDateTime;
import java.util.Map;

import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.InboundPolicy;
import com.warehouseos.inbound.OpsDatabase;
import com.warehouseos.inventory.InventoryPolicy;
import com.warehouseos.outbound.OutboundPolicy;
import com.warehouseos.shipping.ShippingPlanning;
import com.warehouseos.wave.WaveSettings;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class PolicyDrafts {
    enum Family {
        SHIPPING("shipping.policy", "shipping.read", "shipping.configure"),
        OUTBOUND("config.outbound_policy", "outbound.read", "outbound.policy"),
        RECEIVING("config.receiving_policy", "inbound.read", "inbound.policy.write"),
        INVENTORY("inventory.inventory_policy", "inventory.read", "inventory.policy"),
        ALLOCATION("wave.allocation_strategy", "wave.read", "wave.template", "strategy_id"),
        WAVE_RELEASE("wave.release_policy", "wave.read", "wave.template", "policy_id");

        final String relation, read, manage;
        final String waveReference;

        Family(String relation, String read, String manage) {
            this(relation, read, manage, null);
        }

        Family(String relation, String read, String manage, String waveReference) {
            this.relation = relation;
            this.read = read;
            this.manage = manage;
            this.waveReference = waveReference;
        }

        String key(String code) {
            if (waveReference != null) return WaveSettings.policyCode(code);
            if (code != null) throw invalid("This policy does not use a policy code.");
            return "";
        }
    }

    enum Action { VALIDATE, ACTIVATE, RETIRE }

    private static final String TABLE = "config.policy_draft";
    private static final String SCOPED = " WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id";
    private static final String FILTER = SCOPED + " AND family=:family";
    private static final String COLUMNS = """
            SELECT id,family,policy_key,base_revision,payload::text AS policy_payload,status,installed_revision,version,
                   created_by,creation_correlation_id,created_at,updated_at FROM config.policy_draft
            """;

    private final OpsDatabase db;
    private final ObjectMapper json;
    private final OutboundPolicy outbound;
    private final ShippingPlanning shipping;
    private final InboundPolicy receiving;
    private final InventoryPolicy inventory;
    private final WaveSettings waves;

    PolicyDrafts(OpsDatabase db, ObjectMapper json, OutboundPolicy outbound, ShippingPlanning shipping,
                 InboundPolicy receiving, InventoryPolicy inventory, WaveSettings waves) {
        this.db = db;
        this.json = json;
        this.outbound = outbound;
        this.shipping = shipping;
        this.receiving = receiving;
        this.inventory = inventory;
        this.waves = waves;
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public ResultPage<Map<String,Object>> list(long tenant, long warehouse, Family family, String code, CatalogPagination pagination) {
        Scope scope = authorize(tenant, warehouse, family, false);
        var page = pagination.toPageRequest();
        String key = family.key(code);
        long installed = current(scope, family, key);
        String filter = FILTER + " AND policy_key=:key";
        var parameters = v("family", family.name(), "key", key, "size", page.getPageSize(), "offset", page.getOffset());
        var rows = db.rows(COLUMNS + filter + " ORDER BY id DESC LIMIT :size OFFSET :offset", scope, parameters);
        return ResultPage.of(rows.stream().map(row -> project(row, installed)).toList(), page,
                db.count("SELECT count(*) FROM " + TABLE + filter, scope, parameters));
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String,Object> read(long tenant, long warehouse, Family family, long id) {
        Scope scope = authorize(tenant, warehouse, family, false);
        var row = readRow(scope, family, id);
        return project(row, current(scope, family, (String) row.get("policy_key")));
    }

    @Transactional
    public Map<String,Object> createShipping(long tenant, long warehouse, String expected, ShippingPlanning.PolicyWrite input) {
        return create(authorize(tenant, warehouse, Family.SHIPPING, true), Family.SHIPPING, "", expected, input);
    }

    @Transactional
    public Map<String,Object> createOutbound(long tenant, long warehouse, String expected, OutboundPolicy.Settings input) {
        Scope scope = authorize(tenant, warehouse, Family.OUTBOUND, true);
        outbound.validateDraft(tenant, warehouse, input);
        return create(scope, Family.OUTBOUND, "", expected, input);
    }

    @Transactional
    public Map<String,Object> createReceiving(long tenant, long warehouse, String expected, InboundPolicy.Write input) {
        return create(authorize(tenant, warehouse, Family.RECEIVING, true), Family.RECEIVING, "", expected, input);
    }

    @Transactional
    public Map<String,Object> createInventory(long tenant, long warehouse, String expected, InventoryPolicy.Settings input) {
        Scope scope = authorize(tenant, warehouse, Family.INVENTORY, true);
        InventoryPolicy.validateDraft(input);
        return create(scope, Family.INVENTORY, "", expected, input);
    }

    @Transactional
    public Map<String,Object> createAllocation(long tenant, long warehouse, String expected, WaveSettings.Strategy input) {
        Scope scope = authorize(tenant, warehouse, Family.ALLOCATION, true);
        waves.validateDraft(tenant, warehouse, input);
        return create(scope, Family.ALLOCATION, Family.ALLOCATION.key(input.code()), expected, input);
    }

    @Transactional
    public Map<String,Object> createRelease(long tenant, long warehouse, String expected, WaveSettings.ReleasePolicy input) {
        Scope scope = authorize(tenant, warehouse, Family.WAVE_RELEASE, true);
        waves.validateDraft(tenant, warehouse, input);
        return create(scope, Family.WAVE_RELEASE, Family.WAVE_RELEASE.key(input.code()), expected, input);
    }

    private Map<String,Object> create(Scope scope, Family family, String key, String expected, Object input) {
        db.lock(scope);
        long installed = current(scope, family, key);
        match(expected, installed);
        long id = number(db.one("""
                INSERT INTO config.policy_draft(tenant_id,warehouse_id,family,policy_key,base_revision,payload,created_by,creation_correlation_id)
                VALUES (:tenant_id,:warehouse_id,:family,:key,:base,CAST(:payload AS jsonb),:actor,:correlation) RETURNING id
                """, scope, v("family", family.name(), "key", key, "base", installed, "payload", json.writeValueAsString(input),
                "actor", db.actor(), "correlation", db.correlation()), "Policy draft"), "id");
        var draft = project(readRow(scope, family, id), installed);
        db.audit("CREATE_DRAFT", "POLICY_DRAFT", scope, null, v("id", id, "draft", draft));
        return draft;
    }

    @Transactional
    public Map<String,Object> transition(long tenant, long warehouse, Family family, long id, Action action, String expected) {
        Scope scope = authorize(tenant, warehouse, family, true);
        db.lock(scope);
        var row = readRow(scope, family, id);
        match(expected, number(row, "version"));
        String state = (String) row.get("status");
        String key = (String) row.get("policy_key");
        long installed = current(scope, family, key);
        var before = project(row, installed);
        String payload = (String) row.get("policy_payload");
        Long published = null;
        String next = switch (action) {
            case VALIDATE -> {
                if (!"DRAFT".equals(state)) throw conflict("Only a draft can be validated.");
                matchBase(row, installed);
                switch (family) {
                    case OUTBOUND -> outbound.validateDraft(tenant, warehouse, json.readValue(payload, OutboundPolicy.Settings.class));
                    case INVENTORY -> InventoryPolicy.validateDraft(json.readValue(payload, InventoryPolicy.Settings.class));
                    case ALLOCATION -> waves.validateDraft(tenant, warehouse, json.readValue(payload, WaveSettings.Strategy.class));
                    case WAVE_RELEASE -> waves.validateDraft(tenant, warehouse, json.readValue(payload, WaveSettings.ReleasePolicy.class));
                    case SHIPPING, RECEIVING -> { /* Typed payloads are validated when the immutable draft is created. */ }
                }
                yield "VALIDATED";
            }
            case ACTIVATE -> {
                if (!"VALIDATED".equals(state)) throw conflict("Validate the draft before activation.");
                matchBase(row, installed);
                protectWavePlans(scope, family, key);
                String baseEtag = "\"" + installed + "\"";
                var revision = switch (family) {
                    case SHIPPING -> shipping.policy(tenant, warehouse, baseEtag, json.readValue(payload, ShippingPlanning.PolicyWrite.class));
                    case OUTBOUND -> outbound.write(tenant, warehouse, baseEtag, json.readValue(payload, OutboundPolicy.Settings.class));
                    case RECEIVING -> receiving.revise(tenant, warehouse, baseEtag, json.readValue(payload, InboundPolicy.Write.class));
                    case INVENTORY -> inventory.write(tenant, warehouse, baseEtag, json.readValue(payload, InventoryPolicy.Settings.class));
                    case ALLOCATION -> waves.strategy(tenant, warehouse, baseEtag, json.readValue(payload, WaveSettings.Strategy.class));
                    case WAVE_RELEASE -> waves.policy(tenant, warehouse, baseEtag, json.readValue(payload, WaveSettings.ReleasePolicy.class));
                };
                published = Long.parseLong(revision.get("revision").toString());
                yield "ACTIVATED";
            }
            case RETIRE -> {
                if (!"DRAFT".equals(state) && !"VALIDATED".equals(state)) throw conflict("Only an unpublished draft can be retired.");
                yield "RETIRED";
            }
        };
        db.revise(TABLE, scope, row, v("status", next, "installed_revision", published, "updated_at", OffsetDateTime.now()));
        var after = project(readRow(scope, family, id), published == null ? installed : published);
        db.audit(action.name(), "POLICY_DRAFT", scope, v("id", id, "draft", before), v("id", id, "draft", after));
        return after;
    }

    private Scope authorize(long tenant, long warehouse, Family family, boolean manage) {
        db.scope(tenant, warehouse, manage ? EnterpriseSettings.MANAGE : EnterpriseSettings.READ);
        return db.scope(tenant, warehouse, manage ? family.manage : family.read);
    }

    private long current(Scope scope, Family family, String key) {
        String filter = family.waveReference == null ? SCOPED : SCOPED + " AND code=:key";
        return db.count("SELECT coalesce(max(revision),0) FROM " + family.relation + filter, scope, v("key", key));
    }

    private void protectWavePlans(Scope scope, Family family, String key) {
        if (family.waveReference == null) return;
        String query = """
                SELECT count(*) FROM wave.wave_header w JOIN %s p ON p.id=w.%s
                WHERE w.tenant_id=:tenant_id AND w.warehouse_id=:warehouse_id AND p.code=:key
                 AND (w.status IN ('PLANNING','PLANNED','RELEASING') OR (w.status='HELD' AND w.hold_from='PLANNED'))
                """.formatted(family.relation, family.waveReference);
        if (db.count(query, scope, v("key", key)) != 0) throw conflict("Resolve active wave plans using this policy code before activation.");
    }

    private Map<String,Object> readRow(Scope scope, Family family, long id) {
        return db.one(COLUMNS + FILTER + " AND id=:id", scope, v("family", family.name(), "id", id), "Policy draft");
    }

    private Map<String,Object> project(Map<String,Object> row, long installed) {
        var result = present(row);
        result.put("policy", json.readTree((String) result.remove("policy_payload")));
        String state = (String) row.get("status");
        if ("ACTIVATED".equals(state)) {
            result.put("status", number(row, "installed_revision") == installed ? "ACTIVE" : "RETIRED");
        }
        return result;
    }

    private static void matchBase(Map<String,Object> row, long current) {
        match("\"" + number(row, "base_revision") + "\"", current);
    }
}
