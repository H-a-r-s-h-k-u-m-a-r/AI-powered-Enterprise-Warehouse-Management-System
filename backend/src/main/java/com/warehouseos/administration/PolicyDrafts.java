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
        INVENTORY("inventory.inventory_policy", "inventory.read", "inventory.policy");

        final String relation, read, manage;

        Family(String relation, String read, String manage) {
            this.relation = relation;
            this.read = read;
            this.manage = manage;
        }
    }

    enum Action { VALIDATE, ACTIVATE, RETIRE }

    private static final String TABLE = "config.policy_draft";
    private static final String SCOPED = " WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id";
    private static final String FILTER = SCOPED + " AND family=:family";
    private static final String COLUMNS = """
            SELECT id,family,base_revision,payload::text AS policy_payload,status,installed_revision,version,
                   created_by,creation_correlation_id,created_at,updated_at FROM config.policy_draft
            """;

    private final OpsDatabase db;
    private final ObjectMapper json;
    private final OutboundPolicy outbound;
    private final ShippingPlanning shipping;
    private final InboundPolicy receiving;
    private final InventoryPolicy inventory;

    PolicyDrafts(OpsDatabase db, ObjectMapper json, OutboundPolicy outbound, ShippingPlanning shipping,
                 InboundPolicy receiving, InventoryPolicy inventory) {
        this.db = db;
        this.json = json;
        this.outbound = outbound;
        this.shipping = shipping;
        this.receiving = receiving;
        this.inventory = inventory;
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public ResultPage<Map<String,Object>> list(long tenant, long warehouse, Family family, CatalogPagination pagination) {
        Scope scope = authorize(tenant, warehouse, family, false);
        var page = pagination.toPageRequest();
        long installed = current(scope, family);
        var rows = db.rows(COLUMNS + FILTER + " ORDER BY id DESC LIMIT :size OFFSET :offset", scope,
                v("family", family.name(), "size", page.getPageSize(), "offset", page.getOffset()));
        return ResultPage.of(rows.stream().map(row -> project(row, installed)).toList(), page,
                db.count("SELECT count(*) FROM " + TABLE + FILTER, scope, v("family", family.name())));
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String,Object> read(long tenant, long warehouse, Family family, long id) {
        Scope scope = authorize(tenant, warehouse, family, false);
        return project(readRow(scope, family, id), current(scope, family));
    }

    @Transactional
    public Map<String,Object> createShipping(long tenant, long warehouse, String expected, ShippingPlanning.PolicyWrite input) {
        return create(authorize(tenant, warehouse, Family.SHIPPING, true), Family.SHIPPING, expected, input);
    }

    @Transactional
    public Map<String,Object> createOutbound(long tenant, long warehouse, String expected, OutboundPolicy.Settings input) {
        Scope scope = authorize(tenant, warehouse, Family.OUTBOUND, true);
        outbound.validateDraft(tenant, warehouse, input);
        return create(scope, Family.OUTBOUND, expected, input);
    }

    @Transactional
    public Map<String,Object> createReceiving(long tenant, long warehouse, String expected, InboundPolicy.Write input) {
        return create(authorize(tenant, warehouse, Family.RECEIVING, true), Family.RECEIVING, expected, input);
    }

    @Transactional
    public Map<String,Object> createInventory(long tenant, long warehouse, String expected, InventoryPolicy.Settings input) {
        Scope scope = authorize(tenant, warehouse, Family.INVENTORY, true);
        InventoryPolicy.validateDraft(input);
        return create(scope, Family.INVENTORY, expected, input);
    }

    private Map<String,Object> create(Scope scope, Family family, String expected, Object input) {
        db.lock(scope);
        long installed = current(scope, family);
        match(expected, installed);
        long id = number(db.one("""
                INSERT INTO config.policy_draft(tenant_id,warehouse_id,family,base_revision,payload,created_by,creation_correlation_id)
                VALUES (:tenant_id,:warehouse_id,:family,:base,CAST(:payload AS jsonb),:actor,:correlation) RETURNING id
                """, scope, v("family", family.name(), "base", installed, "payload", json.writeValueAsString(input),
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
        long installed = current(scope, family);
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
                    case SHIPPING, RECEIVING -> { /* Typed payloads are validated when the immutable draft is created. */ }
                }
                yield "VALIDATED";
            }
            case ACTIVATE -> {
                if (!"VALIDATED".equals(state)) throw conflict("Validate the draft before activation.");
                matchBase(row, installed);
                String baseEtag = "\"" + installed + "\"";
                var revision = switch (family) {
                    case SHIPPING -> shipping.policy(tenant, warehouse, baseEtag, json.readValue(payload, ShippingPlanning.PolicyWrite.class));
                    case OUTBOUND -> outbound.write(tenant, warehouse, baseEtag, json.readValue(payload, OutboundPolicy.Settings.class));
                    case RECEIVING -> receiving.revise(tenant, warehouse, baseEtag, json.readValue(payload, InboundPolicy.Write.class));
                    case INVENTORY -> inventory.write(tenant, warehouse, baseEtag, json.readValue(payload, InventoryPolicy.Settings.class));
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

    private long current(Scope scope, Family family) {
        return db.count("SELECT coalesce(max(revision),0) FROM " + family.relation + SCOPED, scope, Map.of());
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
