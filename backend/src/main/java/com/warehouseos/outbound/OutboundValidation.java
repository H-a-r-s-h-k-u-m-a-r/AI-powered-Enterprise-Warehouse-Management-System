package com.warehouseos.outbound;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.outbound.OutboundData.*;

@Component
@Profile("local")
class OutboundValidation {
    record HeaderData(Map<String,Object> fields, Map<String,Object> address, Map<String,Object> route) {}
    private record DemandKey(long item, String lot, int shelfLifeDays) {}

    private final OpsDatabase db;
    private final OutboundPolicy policy;

    OutboundValidation(OpsDatabase db, OutboundPolicy policy) { this.db = db; this.policy=policy; }

    HeaderData header(Scope scope, OutboundOrderInput.Header input) {
        String type = definition(scope,"outbound.order_type",input.type(),"order type");
        String priority = definition(scope,"outbound.order_priority",input.priority(),"order priority");
        String level = definition(scope,"outbound.order_service_level",input.serviceLevel(),"service level");
        if (input.lateShipDate().isBefore(input.requestedShipDate())
                || input.deliveryDate()!=null && input.deliveryDate().isBefore(input.requestedShipDate())) {
            throw invalid("Late ship and delivery dates must be on or after the requested ship date.");
        }
        if ("APPOINTMENT".equals(level) && input.deliveryDate()==null) throw invalid("Delivery appointment orders require a delivery date.");

        var store = partner(scope,"master.store_master",input.store(),"store");
        var customer = partner(scope,"master.customer_master",input.customer(),"customer");
        if (store!=null && customer==null) customer = byId(scope,"master.customer_master",id(store,"customer_id"),"store customer");
        if (store!=null && !id(store,"customer_id").equals(id(customer,"id"))) throw invalid("The store belongs to a different customer.");
        var supplier = partner(scope,"master.supplier_master",input.supplier(),"supplier");
        if ("STORE_REPLENISHMENT".equals(type) && store==null) throw invalid("Store replenishment requires an active store.");
        if (List.of("CUSTOMER","WHOLESALE","ECOMMERCE").contains(type) && customer==null) throw invalid("This order type requires an active customer.");
        if ("VENDOR_RETURN".equals(type) && supplier==null) throw invalid("Vendor returns require an active supplier.");

        Map<String,Object> transfer = null;
        if ("TRANSFER".equals(type)) {
            if (input.destinationWarehouseId()==null || input.destinationWarehouseId().equals(scope.warehouseId())) {
                throw invalid("Transfer demand requires a different warehouse within the tenant.");
            }
            if (!db.can(new Scope(scope.tenantId(),null,input.destinationWarehouseId()),READ)) {
                throw invalid("The destination warehouse is unavailable in the authorized scope.");
            }
            transfer = db.optional("""
                    SELECT w.id,w.company_id,w.code,w.name FROM facility.warehouse_master w
                      JOIN tenant.company_master c ON c.id=w.company_id
                     WHERE c.tenant_id=:tenant_id AND w.id=:id
                    """,scope,v("id",input.destinationWarehouseId()));
            if (transfer==null) throw invalid("The destination warehouse is unavailable in this tenant.");
        } else if (input.destinationWarehouseId()!=null) throw invalid("Only transfer orders can target another warehouse.");

        var address = partner(scope,"master.address_master",input.destination(),"delivery address");
        if (address==null) {
            Long addressId = store!=null ? id(store,"address_id") : supplier!=null && "VENDOR_RETURN".equals(type)
                    ? id(supplier,"address_id") : id(customer,"address_id");
            if (addressId!=null) address = byId(scope,"master.address_master",addressId,"delivery address");
        }
        if (address==null && transfer==null) throw invalid("Select an active delivery address.");
        var route = partner(scope,"master.route_master",input.route(),"route");
        if (route==null && Boolean.TRUE.equals(policy.current(scope).get("require_route"))) throw invalid("The warehouse requires an active route.");
        if (route!=null && (address==null || !id(address,"id").equals(id(route,"destination_address_id")))) {
            throw invalid("The route destination must match the selected delivery address.");
        }
        String event = code(input.eventCode());
        if (event!=null && !event.matches("[A-Z0-9][A-Z0-9._-]{0,59}")) throw invalid("Supply a valid seasonal event code.");
        var values = v("order_type",type,"priority",priority,"service_level",level,"customer_id",id(customer,"id"),"store_id",id(store,"id"),
                "supplier_id",id(supplier,"id"),"destination_address_id",id(address,"id"),"route_id",id(route,"id"),
                "destination_warehouse_id",id(transfer,"id"),"destination_company_id",id(transfer,"company_id"),"event_code",event,
                "requested_ship_date",input.requestedShipDate(),"late_ship_date",input.lateShipDate(),
                "delivery_date",input.deliveryDate(),"delivery_instructions",text(input.deliveryInstructions()));
        if (address==null) {
            address = v("code",transfer.get("code"),"name",transfer.get("name"));
        }
        return new HeaderData(values,address,route);
    }

    List<Map<String,Object>> lines(Scope scope,List<OutboundOrderInput.Line> input) {
        var references = new HashSet<String>();
        var demand = new HashSet<DemandKey>();
        var result = new ArrayList<Map<String,Object>>(input.size());
        for (var line : input) {
            String reference = code(line.lineReference());
            if (!references.add(reference)) throw invalid("Duplicate order line reference " + reference + ".");
            var item = item(scope,code(line.item()));
            long itemId = number(item,"id");
            String lot = code(line.lot());
            int shelfLife = line.minShelfLifeDays()==null ? 0 : line.minShelfLifeDays();
            if (!demand.add(new DemandKey(itemId,lot,shelfLife))) throw invalid("Combine duplicate item and lot demand in one line.");
            if (lot!=null && !Boolean.TRUE.equals(item.get("lot_controlled"))) throw invalid("Lot restrictions require a lot-controlled item.");
            if (shelfLife>0 && !Boolean.TRUE.equals(item.get("lot_controlled"))) throw invalid("Shelf-life restrictions require lot tracking.");
            String uom = code(line.uom());
            var conversion = conversion(scope,itemId,uom,String.valueOf(item.get("base_uom")));
            BigDecimal factor = decimal(conversion,"base_factor");
            BigDecimal ordered = line.quantity().multiply(factor).stripTrailingZeros();
            if (ordered.scale()>6 || ordered.precision()-ordered.scale()>18 || ordered.signum()<=0) {
                throw invalid("Converted quantities must be positive and fit six decimal places.");
            }
            if (Boolean.TRUE.equals(item.get("serial_controlled")) && ordered.scale()>0) throw invalid("Serial-controlled demand requires whole base units.");
            result.add(v("line_reference",reference,"item_id",itemId,"item_code",item.get("code"),"requested_uom",uom,
                    "base_uom",item.get("base_uom"),"conversion_factor",factor,"item_version",item.get("version"),
                    "conversion_version",conversion.get("version"),"requested_quantity",line.quantity(),"ordered_quantity",ordered,
                    "lot_code",lot,"min_shelf_life_days",shelfLife));
        }
        return result;
    }

    Map<String,Object> item(Scope scope,String code) {
        var row = db.optional("""
                SELECT i.* FROM master.item_master i JOIN master.item_warehouse w ON w.tenant_id=i.tenant_id AND w.item_id=i.id
                 WHERE w.tenant_id=:tenant_id AND w.warehouse_id=:warehouse_id AND w.status='ACTIVE' AND i.status='ACTIVE'
                   AND i.code=:code
                """,scope,v("code",code));
        if (row==null) throw invalid("Choose an active item assigned to the warehouse: " + code + ".");
        return row;
    }

    Map<String,Object> conversion(Scope scope,long item,String requested,String base) {
        if (base.equals(requested)) return v("base_factor",BigDecimal.ONE,"version",null);
        var conversion = db.optional("""
                SELECT base_factor,version FROM master.item_uom WHERE tenant_id=:tenant_id AND item_id=:item AND code=:uom AND status='ACTIVE'
                """,scope,v("item",item,"uom",requested));
        if (conversion==null) throw invalid("The requested UOM has no active conversion: " + requested + ".");
        return conversion;
    }

    private String definition(Scope scope,String table,String code,String label) {
        var normalized = code(code);
        if (db.count("SELECT count(*) FROM " + table + " WHERE code=:code",scope,v("code",normalized))!=1) {
            throw invalid("Choose a supported " + label + ".");
        }
        return normalized;
    }

    private Map<String,Object> partner(Scope scope,String table,String code,String label) {
        if (text(code)==null) return null;
        var row = db.optional("SELECT * FROM "+table+" WHERE tenant_id=:tenant_id AND code=:code AND status='ACTIVE'",
                scope,v("code",code(code)));
        if (row==null) throw invalid("Choose an active " + label + " in this tenant.");
        return row;
    }

    Map<String,Object> byId(Scope scope,String table,long id,String label) {
        var row = db.optional("SELECT * FROM "+table+" WHERE tenant_id=:tenant_id AND id=:id AND status='ACTIVE'",scope,v("id",id));
        if (row==null) throw invalid("The " + label + " is no longer active.");
        return row;
    }
}
