package com.warehouseos.shipping;

import java.util.Map;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;

/** Called by policy publishers while holding the same warehouse lock used by loading. */
public final class ActiveLoadPolicyGuard {
    private ActiveLoadPolicyGuard() {}

    public static void check(OpsDatabase db, Scope scope) {
        if (db.optional("""
                SELECT id FROM loading.load_header
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND status IN ('OPEN','CLOSED') LIMIT 1
                """, scope, Map.of()) != null) {
            throw OpsDatabase.conflict("Finish or cancel active trailer loads before publishing a new policy revision.");
        }
    }
}
