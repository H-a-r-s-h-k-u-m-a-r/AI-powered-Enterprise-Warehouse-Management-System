package com.warehouseos.outbound;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import com.warehouseos.inventory.InventoryAvailability;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.outbound.OutboundData.*;
import static com.warehouseos.outbound.OutboundLifecycle.date;

@Service
@Profile("local")
public class OutboundEligibility {
    private record Check(String code,String severity,String detail, String lineId) {}
    private record Coverage(BigDecimal requested,BigDecimal coverable,BigDecimal deferred) {}
    private final OpsDatabase db;
    private final OutboundData data;
    private final OutboundOrders orders;
    private final OutboundPolicy policy;
    private final OutboundValidation validation;
    private final InventoryAvailability availability;
    private final ObjectMapper json;

    public record PlanningContext(long revision,LocalDate today,Map<String,Object> policy) {}

    OutboundEligibility(OpsDatabase db,OutboundData data,OutboundOrders orders,OutboundPolicy policy,
            OutboundValidation validation,InventoryAvailability availability,ObjectMapper json) {
        this.db=db; this.data=data; this.orders=orders; this.policy=policy; this.validation=validation;
        this.availability=availability; this.json=json;
    }

    @Transactional
    public List<Map<String,Object>> evaluate(long tenant,long warehouse,List<Long> ids) {
        if (new HashSet<>(ids).size()!=ids.size()) throw invalid("Select each order once.");
        var scope = data.lock(tenant,warehouse,EVALUATE);
        var configuration = policy.current(scope);
        var currentDay = OutboundPolicy.localDate(configuration);
        var candidates = ids.stream().map(id -> db.find(ORDER,scope,id)).toList();
        return candidates.stream().map(order -> evaluate(scope,order,configuration,currentDay)).toList();
    }

    public PlanningContext planningContext(Scope scope) {
        var configuration = policy.current(scope);
        return new PlanningContext(number(configuration,"revision"),OutboundPolicy.localDate(configuration),configuration);
    }

    public List<String> planningBlocks(Scope scope,Map<String,Object> order,PlanningContext context) {
        var findings = new ArrayList<Check>();
        header(scope,order,context.policy(),context.today(),findings);
        return findings.stream().filter(check -> "BLOCK".equals(check.severity())).map(Check::code).distinct().toList();
    }

    public String lineConfigurationBlock(Scope scope,Map<String,Object> line) {
        Map<String,Object> item;
        try {
            item = validation.item(scope,(String)line.get("item_code"));
        } catch (ResponseStatusException invalidItem) {
            return "INVALID_ITEM_CONFIGURATION";
        }
        try {
            String base = (String)line.get("base_uom");
            if (!item.get("base_uom").equals(base)) return "INVALID_UOM_CONVERSION";
            validation.conversion(scope,number(line,"item_id"),(String)line.get("requested_uom"),base);
            return null;
        } catch (ResponseStatusException invalidUom) {
            return "INVALID_UOM_CONVERSION";
        }
    }

    private Map<String,Object> evaluate(Scope scope, Map<String,Object> order, Map<String,Object> config,LocalDate today) {
        long id = number(order,"id");
        var checks = new ArrayList<Check>();
        header(scope,order,config,today,checks);
        var lines = orders.lines(scope,id).stream().filter(row -> List.of("OPEN","BACKORDERED").contains(row.get("status")))
                .filter(row -> decimal(row,"remaining_quantity").signum()>0)
                .sorted(Comparator.comparing((Map<String,Object> row) -> row.get("lot_code")==null)
                        .thenComparing(Comparator.comparingInt((Map<String,Object> row) -> ((Number)row.get("min_shelf_life_days")).intValue()).reversed())
                        .thenComparingLong(row -> number(row,"id"))).toList();
        var itemIds = lines.stream().map(row -> number(row,"item_id")).distinct().toList();
        var balances = availability.available(scope,itemIds);
        var supply = new HashMap<Long,BigDecimal>();
        balances.forEach(row -> supply.put(row.balanceId(),row.quantity()));
        var fields = new ArrayList<Map<String,Object>>();
        boolean someCoverable = false;
        boolean shortage = false;
        LocalDate shipDate = date(order.get("requested_ship_date"));
        LocalDate ship = shipDate.isBefore(today) ? today : shipDate;
        for (var line : lines) {
            long lineId = number(line,"id");
            var coverage = cover(scope,line,ship,balances,supply,checks);
            someCoverable |= coverage.coverable.signum()>0;
            shortage |= coverage.coverable.compareTo(coverage.requested)<0 || coverage.deferred.signum()>0;
            fields.add(v("line_id",Long.toString(lineId),"item_code",line.get("item_code"),"base_uom",line.get("base_uom"),
                    "remaining_quantity",decimal(line,"remaining_quantity").stripTrailingZeros().toPlainString(),
                    "evaluated_quantity",coverage.requested.stripTrailingZeros().toPlainString(),
                    "backordered_quantity",coverage.deferred.stripTrailingZeros().toPlainString(),
                    "coverable_quantity",coverage.coverable.stripTrailingZeros().toPlainString()));
        }
        if (lines.isEmpty()) flag(checks,"NO_OPEN_DEMAND","BLOCK","No open lines have uncommitted demand.",null);
        else if (!someCoverable) flag(checks,"NO_ELIGIBLE_STOCK","BLOCK","No eligible stock covers the evaluated demand.",null);
        else if (shortage && !Boolean.TRUE.equals(config.get("allow_partial"))) {
            flag(checks,"PARTIAL_FULFILLMENT_DISABLED","BLOCK","The warehouse requires full order coverage.",null);
        }
        if (shortage && "BLOCK".equals(config.get("shortage_action"))) {
            flag(checks,"INVENTORY_SHORTAGE","BLOCK","Eligible inventory does not cover all demand.",null);
        } else if (shortage) {
            String reason = "BACKORDER".equals(config.get("shortage_action")) ? "BACKORDER_REVIEW" : "PARTIAL_COVERAGE";
            flag(checks,reason,"WARNING","Review uncovered quantities before future wave release.",null);
        }
        boolean eligible = checks.stream().noneMatch(check -> "BLOCK".equals(check.severity));
        long revision = number(config,"revision");
        var payload = v("checks",checks,"lines",fields);
        var previous = db.optional("""
                SELECT eligible,policy_revision,decisions::text AS decisions FROM outbound.order_eligibility_result
                 WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND order_id=:id ORDER BY id DESC LIMIT 1
                """,scope,v("id",id));
        var result = db.one("""
                INSERT INTO outbound.order_eligibility_result (tenant_id,warehouse_id,order_id,order_version,eligible,planning_date,
                     policy_revision,decisions,actor_id,correlation_id)
                VALUES (:tenant_id,:warehouse_id,:id,:version,:eligible,:day,:revision,CAST(:decisions AS jsonb),:actor,:correlation)
                RETURNING id,order_id,order_version,eligible,planning_date,policy_revision,created_at,actor_id,correlation_id
                """,scope,v("id",id,"version",order.get("version"),"eligible",eligible,"day",today,"revision",revision,
                "decisions",json.writeValueAsString(payload),"actor",db.actor(),"correlation",db.correlation()),"Eligibility result");
        result.putAll(payload);
        data.change(scope,"EVALUATE","outbound_eligibility",null,result);
        if (previous==null || !Boolean.valueOf(eligible).equals(previous.get("eligible")) || number(previous,"policy_revision")!=revision
                || !json.readTree(String.valueOf(previous.get("decisions"))).equals(json.valueToTree(payload))) {
            data.event(scope,"eligibility.changed",order,v("eligible",eligible,"policy_revision",revision,
                    "evaluation_id",result.get("id"),"planning_date",today.toString(),
                    "diagnostic_codes",checks.stream().map(Check::code).distinct().toList()));
        }
        return present(result);
    }

    private void header(Scope scope,Map<String,Object> order,Map<String,Object> config,LocalDate today,List<Check> checks) {
        long id = number(order,"id");
        if (!"OPEN".equals(order.get("status"))) flag(checks,"ORDER_NOT_OPEN","BLOCK","Only validated open demand can be planned.",null);
        if (exists(scope,"outbound.order_hold","released_at IS NULL",id)) flag(checks,"ACTIVE_ORDER_HOLD","BLOCK","The order has an active hold.",null);
        if (exists(scope,"outbound.order_exception","status='OPEN' AND severity='BLOCK'",id)) {
            flag(checks,"UNRESOLVED_EXCEPTION","BLOCK","Resolve the blocking operational exception.",null);
        }
        if (exists(scope,"outbound.order_release_request","status IN ('REQUESTED','RELEASED')",id)
                || exists(scope,FULFILLMENT,"planned_quantity+allocated_quantity>shipped_quantity",id)) {
            flag(checks,"PLANNING_COMMITMENT_EXISTS","BLOCK","This order already has downstream commitments.",null);
        }
        if (!active(scope,"master.customer_master",OutboundData.id(order,"customer_id"))
                || !active(scope,"master.store_master",OutboundData.id(order,"store_id"))
                || !active(scope,"master.supplier_master",OutboundData.id(order,"supplier_id"))
                || !active(scope,"master.address_master",OutboundData.id(order,"destination_address_id"))) {
            flag(checks,"INVALID_DESTINATION","BLOCK","A customer, store, supplier or address is inactive.",null);
        }
        var route = OutboundData.id(order,"route_id");
        if (route==null && Boolean.TRUE.equals(config.get("require_route")) || route!=null && db.count("""
                SELECT count(*) FROM master.route_master WHERE tenant_id=:tenant_id AND id=:id AND status='ACTIVE'
                    AND destination_address_id=:destination
                """,scope,v("id",route,"destination",order.get("destination_address_id")))!=1) {
            flag(checks,"MISSING_ROUTE","BLOCK","An active matching route is required.",null);
        }
        var requested = date(order.get("requested_ship_date"));
        var late = date(order.get("late_ship_date"));
        if (requested.isAfter(today.plusDays(number(config,"planning_days")))) {
            flag(checks,"OUTSIDE_PLANNING_WINDOW","BLOCK","Requested ship date is outside the warehouse's local planning window.",null);
        } else if (requested.isBefore(today)) flag(checks,"REQUESTED_SHIP_DATE_PASSED","WARNING","The local requested ship date has passed.",null);
        if (late.isBefore(today)) {
            flag(checks,"LATE_SHIP_DATE_PASSED","BLOCK".equals(config.get("late_ship_action"))?"BLOCK":"WARNING",
                    "The warehouse-local late ship date has passed.",null);
        }
        long rank = db.count("SELECT rank::bigint FROM outbound.order_priority WHERE code=:priority",scope,v("priority",order.get("priority")));
        if (rank>number(config,"max_priority_rank")) flag(checks,"PRIORITY_OUTSIDE_POLICY","BLOCK","Priority is outside this warehouse policy.",null);
        String events = (String)config.get("event_codes");
        if (order.get("event_code")!=null && !events.isEmpty() && !List.of(events.split(",")).contains(order.get("event_code"))) {
            flag(checks,"EVENT_NOT_ENABLED","BLOCK","The order's seasonal event is outside the planning policy.",null);
        }
    }

    private Coverage cover(Scope scope,Map<String,Object> line,LocalDate ship,List<InventoryAvailability.Available> balances,
            Map<Long,BigDecimal> supply,List<Check> checks) {
        long id = number(line,"id");
        var deferred = decimal(line,"backordered_quantity");
        var open = decimal(line,"remaining_quantity").subtract(deferred).max(BigDecimal.ZERO);
        var itemId = number(line,"item_id");
        Map<String,Object> item;
        try { item = validation.item(scope,(String)line.get("item_code")); }
        catch (ResponseStatusException invalidItem) {
            flag(checks,"INVALID_ITEM_CONFIGURATION","BLOCK",invalidItem.getReason(),id);
            return new Coverage(open,BigDecimal.ZERO,deferred);
        }
        String base = (String)line.get("base_uom");
        try {
            if (!item.get("base_uom").equals(base)) throw invalid("The current base UOM differs from this accepted order line.");
            var conversion = validation.conversion(scope,itemId,(String)line.get("requested_uom"),base);
            if (decimal(conversion,"base_factor").compareTo(decimal(line,"conversion_factor"))!=0) {
                flag(checks,"CONVERSION_VERSION_CHANGED","WARNING","The line still uses its accepted historical conversion.",id);
            }
        } catch (ResponseStatusException invalidUom) {
            flag(checks,"INVALID_UOM_CONVERSION","BLOCK",invalidUom.getReason(),id);
            return new Coverage(open,BigDecimal.ZERO,deferred);
        }
        String lot = (String)line.get("lot_code");
        long shelf = number(line,"min_shelf_life_days");
        BigDecimal needed = open;
        for (var available : balances) {
            if (needed.signum()==0) break;
            if (available.itemId()!=itemId || lot!=null && !lot.equals(available.lot())) continue;
            var expiry = available.expiry();
            if (shelf>0 && (expiry==null || expiry.isBefore(ship.plusDays(shelf))) || expiry!=null && !expiry.isAfter(ship)) continue;
            var remaining = supply.get(available.balanceId());
            var take = remaining.min(needed);
            supply.put(available.balanceId(),remaining.subtract(take));
            needed = needed.subtract(take);
        }
        if ((lot!=null || shelf>0) && needed.signum()>0) {
            flag(checks,"LOT_OR_SHELF_LIFE_SHORTAGE","WARNING","Eligible lots do not cover the entire line.",id);
        }
        return new Coverage(open,open.subtract(needed),deferred);
    }

    private boolean exists(Scope scope,String table,String condition,long order) {
        return db.count("SELECT count(*) FROM "+table+" WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id"
                +" AND order_id=:order AND "+condition,scope,v("order",order))>0;
    }

    private boolean active(Scope scope,String table,Long id) {
        return id==null || db.count("SELECT count(*) FROM "+table+" WHERE tenant_id=:tenant_id AND id=:id AND status='ACTIVE'",
                scope,v("id",id))==1;
    }

    private static void flag(List<Check> checks,String code,String severity,String detail,Long lineId) {
        checks.add(new Check(code,severity,detail,lineId==null?null:lineId.toString()));
    }
}
