package com.warehouseos.inventory;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import static com.warehouseos.inbound.OpsDatabase.*;

@Component
@Profile("local")
public class InventoryAvailability {
    static final String FEFO = "expiration_date NULLS LAST, received_at, id";

    public record Available(long balanceId,long itemId,String lot,LocalDate expiry,BigDecimal quantity) {}
    private final OpsDatabase db;

    InventoryAvailability(OpsDatabase db) { this.db=db; }

    public List<Available> available(Scope authorizedScope,List<Long> itemIds) {
        if (itemIds.isEmpty()) return List.of();
        return db.rows("""
                SELECT id,item_id,lot_code,expiration_date,allocatable_quantity FROM inventory.position
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND item_id IN (:items) AND allocatable_quantity>0
                ORDER BY """+" "+FEFO,authorizedScope,v("items",itemIds)).stream().map(row -> new Available(number(row,"id"),
                number(row,"item_id"),(String)row.get("lot_code"),
                row.get("expiration_date") instanceof java.sql.Date date ? date.toLocalDate() : (LocalDate)row.get("expiration_date"),
                decimal(row,"allocatable_quantity"))).toList();
    }
}
