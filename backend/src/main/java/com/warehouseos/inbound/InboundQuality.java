package com.warehouseos.inbound;

import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import com.warehouseos.inventory.InventoryLedger;
import static com.warehouseos.inbound.InboundOrders.requireStatus;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class InboundQuality {
    record Result(@NotNull @Pattern(regexp = "PASSED|FAILED") String outcome,
            @NotBlank @Size(max = 500) String notes) {}
    record Resolution(@Positive Long reasonCodeId, @NotBlank @Size(max = 500) String notes) {}

    private final OpsDatabase db;
    private final InventoryLedger stock;

    InboundQuality(OpsDatabase db, InventoryLedger stock) {
        this.db = db;
        this.stock = stock;
    }

    void request(Scope scope, long receipt, long line, long balance) {
        var inspection = db.insert("quality.inspection_request", scope, v("receipt_id", receipt, "receipt_line_id", line,
                "balance_id", balance, "status", "OPEN", "actor_id", db.actor()));
        db.audit("OPEN", "inspection_request", scope, null, inspection);
    }

    @Transactional
    public Map<String, Object> inspect(long tenant, long warehouse, long id, String expected, Result input) {
        var scope = db.scope(tenant, warehouse, QUALITY_EXECUTE);
        db.lock(scope);
        var before = db.find("quality.inspection_request", scope, id);
        match(expected, number(before, "version"));
        requireStatus(before, "OPEN");
        boolean passed = "PASSED".equals(input.outcome());
        var balance = db.find("inventory.inventory_balance", scope, number(before, "balance_id"));
        stock.inspection(scope, balance, passed);
        var result = db.insert("quality.inspection_result", scope, v("inspection_id", id, "outcome", input.outcome(),
                "notes", input.notes().strip(), "actor_id", db.actor()));
        var after = db.revise("quality.inspection_request", scope, before, v("status", input.outcome()));
        if (!passed) ReceivingEngine.exception(db, scope, number(before, "receipt_id"), number(before, "receipt_line_id"),
                "INSPECTION_FAILED", "The inspection failed and the received stock remains blocked.");
        db.audit(input.outcome(), "inspection_request", scope, before, after);
        db.audit("CREATE", "inspection_result", scope, null, result);
        db.event("quality.inspection.completed", "inspection_request", scope, id, v("inspection_id", id,
                "result_id", result.get("id"), "balance_id", balance.get("id"), "outcome", input.outcome()));
        return present(after);
    }

    @Transactional
    public Map<String, Object> resolve(long tenant, long warehouse, long id, String expected, Resolution input) {
        var scope = db.scope(tenant, warehouse, RECEIVE);
        db.lock(scope);
        var before = db.find("inbound.receipt_exception", scope, id);
        match(expected, number(before, "version"));
        requireStatus(before, "OPEN");
        if (input.reasonCodeId() != null && db.optional("""
                SELECT id FROM master.reason_code WHERE tenant_id = :tenant_id AND id = :id AND status = 'ACTIVE'
                  AND transaction_type = 'RECEIVING_DISCREPANCY' FOR SHARE
                """, scope, v("id", input.reasonCodeId())) == null) {
            throw invalid("Choose an active receiving discrepancy reason code in this tenant.");
        }
        var after = db.revise("inbound.receipt_exception", scope, before, v("status", "RESOLVED",
                "reason_code_id", input.reasonCodeId(), "resolution", input.notes().strip()));
        db.audit("RESOLVE", "receipt_exception", scope, before, after);
        return present(after);
    }
}
