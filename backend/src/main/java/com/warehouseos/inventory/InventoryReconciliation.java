package com.warehouseos.inventory;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class InventoryReconciliation {
    static final String RECONCILE = "inventory.reconcile";
    private static final String SNAPSHOT = "inventory.stock_snapshot";
    private static final String SESSION = "inventory.reconciliation_session";
    private static final int MAX_ROWS = 5000;

    record Snapshot(@NotBlank @Size(max=100) String controlReference) {}
    record ExternalLine(@NotBlank @Size(max=100) String item, @NotBlank @Size(max=16) String uom,
            @NotNull @PositiveOrZero @Digits(integer=18, fraction=6) BigDecimal quantity) {}
    record Import(@NotNull @Positive Long localSnapshotId, @NotBlank @Size(max=60) String source,
            @NotNull OffsetDateTime observedAt, @NotBlank @Size(max=100) String controlReference,
            @NotNull @Size(max=MAX_ROWS) List<@NotNull @Valid ExternalLine> lines) {}
    record Review(@NotBlank @Size(max=500) String note) {}
    private record Mapping(Long itemId, BigDecimal quantity, String status) {}
    private record Comparison(BigDecimal local, BigDecimal external, BigDecimal predicted, BigDecimal delta) {}

    private final OpsDatabase db;
    private final InventoryPolicy policies;

    InventoryReconciliation(OpsDatabase db, InventoryPolicy policies) {
        this.db = db;
        this.policies = policies;
    }

    @Transactional
    public JsonNode capture(long tenant, long warehouse, String key, Snapshot input) {
        var scope = lock(tenant, warehouse);
        return db.replay(scope, "INVENTORY_SNAPSHOT", key, input, () -> {
            long watermark = db.count("""
                    SELECT COALESCE(max(id),0) FROM inventory.inventory_transaction
                    WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    """, scope, Map.of());
            var saved = db.insert(SNAPSHOT, scope, v("control_reference", input.controlReference().strip(),
                    "ledger_watermark", watermark, "actor_id", db.actor(), "correlation_id", db.correlation()));
            db.execute("""
                    INSERT INTO inventory.snapshot_line (tenant_id,warehouse_id,snapshot_id,item_id,item_code,base_uom,quantity)
                    SELECT tenant_id,warehouse_id,:snapshot,item_id,item_code,base_uom,sum(quantity)
                      FROM inventory.position WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND quantity>0
                     GROUP BY tenant_id,warehouse_id,item_id,item_code,base_uom
                    """, scope, v("snapshot", saved.get("id")));
            db.audit("CAPTURE", "stock_snapshot", scope, null, saved);
            return present(saved);
        });
    }

    @Transactional
    public JsonNode importSnapshot(long tenant, long warehouse, String key, Import input) {
        validateImport(input);
        var scope = lock(tenant, warehouse);
        return db.replay(scope, "INVENTORY_RECONCILIATION", key, input, () -> reconcile(scope, input));
    }

    private Map<String, Object> reconcile(Scope scope, Import input) {
        var snapshot = db.find(SNAPSHOT, scope, input.localSnapshotId());
        String source = input.source().strip().toUpperCase(Locale.ROOT);
        var session = db.insert(SESSION, scope, v("snapshot_id", input.localSnapshotId(), "source_system", source,
                "observed_at", input.observedAt(), "control_reference", input.controlReference().strip(), "status", "MATCHED",
                "actor_id", db.actor(), "correlation_id", db.correlation()));
        long id = number(session, "id");
        var observed = readExternal(scope, id, input.lines());
        var local = new LinkedHashMap<Long, BigDecimal>();
        db.rows("""
                SELECT item_id,quantity FROM inventory.snapshot_line WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                 AND snapshot_id=:snapshot
                """, scope, v("snapshot", input.localSnapshotId()))
                .forEach(row -> local.put(number(row,"item_id"), decimal(row,"quantity")));
        var items = new TreeSet<Long>(local.keySet());
        items.addAll(observed.keySet());
        var capturedAt = ((java.sql.Timestamp) snapshot.get("captured_at")).toInstant().atOffset(ZoneOffset.UTC);
        var policy = policies.latest(scope);
        long minutes = policy == null ? 60 : number(policy, "reconciliation_window_minutes");
        boolean timingGap = Duration.between(capturedAt, input.observedAt()).abs().compareTo(Duration.ofMinutes(minutes)) > 0;
        for (long item : items) {
            var lines = observed.getOrDefault(item, List.of());
            if (lines.size() > 1 || !lines.isEmpty() && lines.getFirst().get("base_quantity") == null) continue;
            compare(scope, id, item, local.get(item), lines.isEmpty() ? null : lines.getFirst(), capturedAt, input.observedAt(), timingGap);
        }
        if (timingGap && items.isEmpty()) {
            issue(scope, id, null, null, "TIMING_DIFFERENCE", null, "Snapshot times exceed the configured comparison window.");
        }
        long issues = db.count("""
                SELECT count(*) FROM inventory.reconciliation_detail WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND session_id=:id
                """, scope, v("id", id));
        if (issues > 0) session = db.one("""
                UPDATE inventory.reconciliation_session SET status='REVIEW'
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id RETURNING *
                """, scope, v("id", id), "Reconciliation");
        db.audit("IMPORT", "inventory_reconciliation", scope, null, session);
        var response = present(session);
        response.put("issue_count", issues);
        db.event("inventory.reconciliation.completed", "inventory_reconciliation", scope, id, response);
        return response;
    }

    private Map<Long, List<Map<String, Object>>> readExternal(Scope scope, long session, List<ExternalLine> input) {
        var mapped = new LinkedHashMap<Long, List<Map<String, Object>>>();
        var codes = new HashSet<String>();
        int rowNumber = 0;
        for (var row : input) {
            var result = map(scope, row);
            var saved = db.insert("inventory.external_snapshot_line", scope, v("session_id", session,
                    "row_number", ++rowNumber, "item_reference", row.item().strip(), "uom", InventoryLedger.code(row.uom()),
                    "reported_quantity", row.quantity(), "item_id", result.itemId, "base_quantity", result.quantity,
                    "mapping_status", result.status));
            long line = number(saved, "id");
            if (!"MAPPED".equals(result.status)) {
                issue(scope, session, result.itemId, line, result.status, null, "Review the active item assignment and base-UOM conversion.");
            }
            boolean duplicate;
            if (result.itemId == null) duplicate = !codes.add(InventoryLedger.code(row.item()));
            else {
                var group = mapped.computeIfAbsent(result.itemId, ignored -> new ArrayList<>());
                duplicate = !group.isEmpty();
                group.add(saved);
            }
            if (duplicate) issue(scope, session, result.itemId, line, "DUPLICATE_EXTERNAL", null, "More than one input row identifies this item.");
        }
        return mapped;
    }

    private Mapping map(Scope scope, ExternalLine row) {
        var items = db.rows("""
                SELECT i.id,i.base_uom,u.base_factor FROM master.item_master i
                  JOIN master.item_warehouse w ON w.tenant_id=i.tenant_id AND w.item_id=i.id
                  LEFT JOIN master.item_uom u ON u.tenant_id=i.tenant_id AND u.item_id=i.id AND u.code=:uom AND u.status='ACTIVE'
                 WHERE w.tenant_id=:tenant_id AND w.warehouse_id=:warehouse_id AND w.status='ACTIVE' AND i.status='ACTIVE'
                   AND (i.code=:code OR i.external_id=:reference)
                """, scope, v("code", InventoryLedger.code(row.item()), "reference", row.item().strip(),
                "uom", InventoryLedger.code(row.uom())));
        if (items.size() != 1) return new Mapping(null,null,"INVALID_MAPPING");
        var item = items.getFirst();
        long itemId = number(item,"id");
        var factor = InventoryLedger.code(row.uom()).equals(item.get("base_uom")) ? BigDecimal.ONE : (BigDecimal) item.get("base_factor");
        if (factor == null) return new Mapping(itemId,null,"INVALID_UOM");
        var normalized = row.quantity().multiply(factor).stripTrailingZeros();
        if (normalized.scale()>6 || normalized.precision()-normalized.scale()>18) return new Mapping(itemId,null,"INVALID_UOM");
        return new Mapping(itemId,normalized,"MAPPED");
    }

    private void compare(Scope scope, long session, long item, BigDecimal local, Map<String,Object> line,
            OffsetDateTime captured, OffsetDateTime observed, boolean timingGap) {
        BigDecimal external = line == null ? null : decimal(line,"base_quantity");
        Long lineId = line == null ? null : number(line, "id");
        BigDecimal wms = local == null ? BigDecimal.ZERO : local;
        boolean later = observed.isAfter(captured);
        BigDecimal delta = BigDecimal.ZERO;
        var stream = db.rows("""
                SELECT t.id,t.created_at,t.stock_delta,t.correlation_id
                  FROM inventory.inventory_transaction t JOIN inventory.inventory_balance b ON b.id=t.balance_id
                  JOIN inventory.lpn_detail d ON d.id=b.detail_id
                 WHERE t.tenant_id=:tenant_id AND t.warehouse_id=:warehouse_id AND d.item_id=:item
                   AND t.created_at>:start AND t.created_at<=:end AND t.stock_delta<>0 ORDER BY t.id
                """, scope, v("item", item, "start", later ? captured : observed, "end", later ? observed : captured));
        for (var transaction : stream) {
            delta = delta.add(decimal(transaction,"stock_delta"));
            db.insert("inventory.reconciliation_evidence", scope, v("session_id", session, "item_id", item,
                    "transaction_id", transaction.get("id"), "stock_delta", transaction.get("stock_delta"),
                    "occurred_at", dbTime(transaction,"created_at"), "correlation_id", transaction.get("correlation_id")));
        }
        BigDecimal predicted = later ? wms.add(delta) : wms.subtract(delta);
        var comparison = new Comparison(local,external,predicted,later ? delta : delta.negate());
        if (timingGap || delta.signum()!=0) issue(scope,session,item,lineId,"TIMING_DIFFERENCE",comparison,
                "Compare the dated ledger interval before classifying the difference.");
        if (line == null) issue(scope,session,item,null,"MISSING_EXTERNAL",comparison,"WMS held stock for an absent external item row.");
        else if (local == null && external.signum()>0) issue(scope,session,item,lineId,"MISSING_WMS",comparison,"No positive WMS balance was captured for this item.");
        else if (wms.compareTo(external)!=0) issue(scope,session,item,lineId,"QUANTITY_DIFFERENCE",comparison,"The reported base quantity differs from captured WMS stock.");
        BigDecimal externalOrZero = external == null ? BigDecimal.ZERO : external;
        if (predicted.compareTo(externalOrZero)==0) return;
        if (pendingReceipts(scope,session,item,captured,observed)) {
            issue(scope,session,item,lineId,"PENDING_CONFIRMATION",comparison,"Linked receiving records are open or missing a durable completion event.");
        }
        issue(scope,session,item,lineId,"UNEXPLAINED",comparison,"The known stock ledger interval does not account for the remaining difference.");
    }

    private boolean pendingReceipts(Scope scope, long session, long item, OffsetDateTime captured, OffsetDateTime observed) {
        var rows = db.rows("""
                SELECT DISTINCT ON (r.id) r.id,l.created_at,t.correlation_id
                  FROM inbound.receipt r JOIN inbound.receipt_line l ON l.receipt_id=r.id
                  JOIN inventory.inventory_transaction t ON t.balance_id=l.balance_id AND t.action='RECEIVE'
                 WHERE r.tenant_id=:tenant_id AND r.warehouse_id=:warehouse_id AND l.item_id=:item
                   AND l.created_at<=:cutoff
                   AND (r.status<>'COMPLETED' OR NOT EXISTS (
                    SELECT 1 FROM event.outbox_event e WHERE e.tenant_id=r.tenant_id AND e.warehouse_id=r.warehouse_id
                      AND e.event_type='receipt.completed' AND e.aggregate_type='receipt' AND e.aggregate_id=r.id))
                 ORDER BY r.id,l.created_at,t.id
                """, scope, v("item",item,"cutoff",captured.isAfter(observed) ? captured : observed));
        for (var receipt : rows) db.insert("inventory.reconciliation_evidence",scope,v("session_id",session,
                "item_id",item,"receipt_id",receipt.get("id"),"occurred_at",dbTime(receipt,"created_at"),
                "correlation_id",receipt.get("correlation_id")));
        return !rows.isEmpty();
    }

    private void issue(Scope scope, long session, Long item, Long line, String kind, Comparison quantities, String description) {
        db.insert("inventory.reconciliation_detail",scope,v("session_id",session,"input_line_id",line,"item_id",item,"kind",kind,
                "wms_quantity",quantities == null ? null : quantities.local,"external_quantity",quantities == null ? null : quantities.external,
                "expected_external_quantity",quantities == null ? null : quantities.predicted,
                "observed_delta",quantities == null ? null : quantities.delta,"description",description));
    }

    @Transactional
    public Map<String, Object> review(long tenant, long warehouse, long id, String version, Review input) {
        var scope = lock(tenant, warehouse);
        var before = db.find(SESSION,scope,id);
        match(version, number(before,"version"));
        if (!"REVIEW".equals(before.get("status"))) throw conflict("This reconciliation has no open review.");
        var after = db.revise(SESSION,scope,before,v("status","RESOLVED","review_note",input.note().strip(),
                "reviewer_id",db.actor(),"reviewed_at",OffsetDateTime.now(ZoneOffset.UTC)));
        db.audit("RESOLVE","inventory_reconciliation",scope,before,after);
        return present(after);
    }

    private static OffsetDateTime dbTime(Map<String,Object> row, String key) {
        return ((java.sql.Timestamp) row.get(key)).toInstant().atOffset(ZoneOffset.UTC);
    }

    private Scope lock(long tenant,long warehouse) {
        var scope = db.scope(tenant,warehouse,RECONCILE);
        db.lock(scope);
        return scope;
    }

    private static void validateImport(Import input) {
        if (input.localSnapshotId()==null || input.localSnapshotId()<1 || invalidText(input.source(),60)
                || invalidText(input.controlReference(),100) || input.observedAt()==null
                || input.observedAt().isAfter(OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(5))
                || input.lines()==null || input.lines().size()>MAX_ROWS) throw invalid("Invalid external snapshot metadata.");
        for (var row : input.lines()) {
            if (row==null || invalidText(row.item(),100) || invalidText(row.uom(),16) || row.quantity()==null
                    || row.quantity().signum()<0 || row.quantity().scale()>6
                    || row.quantity().precision()-row.quantity().scale()>18) {
                throw invalid("Each external row requires an item, UOM and nonnegative base-precision quantity.");
            }
        }
    }

    private static boolean invalidText(String value,int size) {
        return value==null || value.isBlank() || value.length()>size
                || value.codePoints().anyMatch(Character::isISOControl);
    }
}
