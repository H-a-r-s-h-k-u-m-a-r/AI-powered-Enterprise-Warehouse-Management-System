package com.warehouseos.wave;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import com.warehouseos.iam.Scope;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.wave.WaveData.*;

@Component
@Profile("local")
class AllocationPreview {
    private static final BigDecimal ZERO=BigDecimal.ZERO;
    record Pick(String method,BigDecimal quantity) {}
    record Candidate(Map<String,Object> position,int rank,BigDecimal observed,BigDecimal allocated,String method,String decision) {}
    record Line(Map<String,Object> demand,List<Candidate> candidates,BigDecimal planned,BigDecimal shortfall,
            BigDecimal reserveCoverage,String issue) {}
    record Preview(WaveMembership.PlanningInput input,List<Line> lines,BigDecimal planned,BigDecimal shortage,
            boolean releasable,String digest) {}
    private record Packaging(BigDecimal pallet,BigDecimal carton) {}

    private final WaveData data;
    private final WaveMembership membership;

    AllocationPreview(WaveData data,WaveMembership membership) { this.data=data; this.membership=membership; }

    Preview calculate(Scope scope,Map<String,Object> wave) {
        var input=membership.input(scope,wave);
        var itemIds=input.demand().stream().map(row -> number(row,"item_id")).distinct().toList();
        var strategy=input.config().strategy();
        var policy=input.config().policy();
        var positions=positions(scope,itemIds,number(strategy,"id"));
        var packaging=packaging(scope,itemIds);
        var supply=new HashMap<Long,BigDecimal>();
        positions.values().forEach(list -> list.forEach(position -> supply.put(number(position,"id"),decimal(position,"allocatable_quantity"))));
        var usedLocations=new HashSet<Long>();
        var orderBlocks=new HashMap<Long,List<String>>();
        var lines=new ArrayList<Line>();
        BigDecimal planned=ZERO,shortage=ZERO;
        boolean hasBlockedDemand=false;
        for (var demand : input.demand()) {
            long item=number(demand,"item_id"), order=number(demand,"order_id");
            var blocks=orderBlocks.computeIfAbsent(order,id -> membership.blocks(scope,membership.order(scope,id),input.config(),input.context()));
            String blocked=blocks.isEmpty()?membership.currentLineBlock(scope,demand):blocks.getFirst();
            var line=allocate(demand,positions.getOrDefault(item,List.of()),packaging.getOrDefault(item,new Packaging(null,null)),
                    supply,usedLocations,strategy,policy,input.context().today(),blocked);
            hasBlockedDemand |= blocked!=null;
            lines.add(line);
            planned=planned.add(line.planned);
            shortage=shortage.add(line.shortfall);
        }
        var outbound=input.context().policy();
        boolean allowsPartial=Boolean.TRUE.equals(policy.get("allow_partial")) && !"BLOCK".equals(policy.get("shortage_action"))
                && Boolean.TRUE.equals(outbound.get("allow_partial")) && !"BLOCK".equals(outbound.get("shortage_action"));
        boolean permitsDisposition=!"BACKORDER".equals(policy.get("shortage_action")) || Boolean.TRUE.equals(outbound.get("allow_backorder"));
        boolean release=!hasBlockedDemand && planned.signum()>0 && (shortage.signum()==0 || allowsPartial && permitsDisposition);
        var key=new ArrayList<Map<String,Object>>();
        for (var item : lines) {
            var row=item.demand;
            var picks=item.candidates.stream().filter(candidate -> candidate.allocated.signum()>0)
                    .map(candidate -> v("balance",candidate.position.get("id"),"version",candidate.position.get("version"),
                            "location",candidate.position.get("location_id"),"face_revision",candidate.position.get("face_revision"),
                            "observed",candidate.observed,"quantity",candidate.allocated,"method",candidate.method)).toList();
            key.add(v("id",row.get("wave_demand_id"),"order_version",row.get("order_version"),"line_version",row.get("version"),
                    "fulfillment_version",row.get("fulfillment_version"),"quantity",row.get("demand_quantity"),
                    "issue",item.issue,"resupply",item.reserveCoverage,"selected",picks));
        }
        String digest=data.db.fingerprint(v("lines",key,"releasable",release,"weight",input.workload().weight(),"volume",input.workload().volume()));
        return new Preview(input,lines,planned,shortage,release,digest);
    }

    private Line allocate(Map<String,Object> demand,List<Map<String,Object>> input,Packaging packaging,Map<Long,BigDecimal> supply,
            HashSet<Long> usedLocations,Map<String,Object> strategy,Map<String,Object> policy,LocalDate today,String blocked) {
        var ordered=new ArrayList<>(input);
        BigDecimal requested=decimal(demand,"demand_quantity");
        ordered.sort(ranking(demand,strategy,packaging,requested,supply,usedLocations));
        LocalDate ship=date(demand.get("requested_ship_date"));
        LocalDate reference=ship.isAfter(today)?ship:today;
        var candidates=new ArrayList<Candidate>();
        var reserve=new ArrayList<Map<String,Object>>();
        BigDecimal pending=requested;
        int rank=0;
        for (var stock : ordered) {
            long balance=number(stock,"id");
            BigDecimal observed=decimal(stock,"allocatable_quantity");
            BigDecimal available=supply.get(balance);
            String reason=blocked==null?reject(stock,demand,reference):blocked;
            Pick pick=null;
            if (reason==null && available.signum()==0) reason="SUPPLY_ALREADY_SELECTED";
            if (reason==null && Boolean.TRUE.equals(policy.get("require_pick_face")) && !Boolean.TRUE.equals(stock.get("pick_face"))) {
                reason="PICK_FACE_REQUIRED";
                if (pick(demand,stock,strategy,packaging,requested,available)!=null) reserve.add(stock);
            }
            if (reason==null && pending.signum()==0) reason="DEMAND_SATISFIED";
            if (reason==null) {
                pick=pick(demand,stock,strategy,packaging,pending,available);
                reason=pick==null?"PACKAGING_INCOMPATIBLE":"SELECTED";
            }
            if (pick!=null) {
                pending=pending.subtract(pick.quantity);
                supply.put(balance,available.subtract(pick.quantity));
                usedLocations.add(number(stock,"location_id"));
            }
            candidates.add(new Candidate(stock,++rank,observed,pick==null?ZERO:pick.quantity,pick==null?null:pick.method,reason));
        }
        BigDecimal reserveBudget=ZERO;
        for (var stock : reserve) {
            if (reserveBudget.compareTo(pending)>=0) break;
            long id=number(stock,"id");
            var available=supply.get(id);
            var take=pick(demand,stock,strategy,packaging,pending.subtract(reserveBudget),available);
            if (take==null) continue;
            reserveBudget=reserveBudget.add(take.quantity);
            supply.put(id,available.subtract(take.quantity));
        }
        String issue=pending.signum()==0?null:blocked!=null?blocked:reserveBudget.signum()>0?"PICK_FACE_SHORTAGE":"INSUFFICIENT_ELIGIBLE_STOCK";
        return new Line(demand,candidates,requested.subtract(pending),pending,reserveBudget,issue);
    }

    private static Comparator<Map<String,Object>> ranking(Map<String,Object> demand,Map<String,Object> strategy,Packaging packaging,
            BigDecimal requested,Map<Long,BigDecimal> supply,HashSet<Long> location) {
        Comparator<Map<String,Object>> order=Comparator.comparingLong(row -> number(row,"zone_priority"));
        if (Boolean.TRUE.equals(strategy.get("prefer_pick_face"))) {
            order=order.thenComparing(row -> !Boolean.TRUE.equals(row.get("pick_face")));
        }
        if (Boolean.TRUE.equals(strategy.get("consolidate"))) {
            order=order.thenComparing(row -> !location.contains(number(row,"location_id")))
                    .thenComparing(row -> decimal(row,"allocatable_quantity"),Comparator.reverseOrder());
        }
        if (!"EACH".equals(strategy.get("packaging"))) {
            order=order.thenComparingInt(row -> preference(pick(demand,row,strategy,packaging,requested,supply.get(number(row,"id")))));
        }
        if ("FEFO".equals(strategy.get("ordering"))) {
            order=order.thenComparing(row -> date(row.get("expiration_date")),Comparator.nullsLast(Comparator.naturalOrder()));
        } else if ("LOCATION".equals(strategy.get("ordering"))) {
            order=order.thenComparingLong(row -> number(row,"strategy_priority"));
        }
        return order.thenComparing(row -> ((java.sql.Timestamp)row.get("received_at")).toInstant())
                .thenComparingLong(row -> number(row,"strategy_priority")).thenComparingLong(row -> number(row,"id"));
    }

    private static int preference(Pick pick) {
        if (pick==null) return 4;
        return switch (pick.method) {
            case "PALLET" -> 0;
            case "CASE" -> 1;
            default -> 2;
        };
    }

    private static Pick pick(Map<String,Object> demand,Map<String,Object> stock,Map<String,Object> strategy,
            Packaging packaging,BigDecimal pending,BigDecimal available) {
        BigDecimal cap=pending.min(available);
        if (cap.signum()<=0) return null;
        String selected=(String)strategy.get("packaging");
        String mode=(String)demand.get("pick_mode");
        boolean mixed="MIXED".equals(mode);
        BigDecimal pallet=packaging.pallet, carton=packaging.carton;
        if (("PALLET".equals(selected) || "MIXED".equals(selected)) && (mixed || "PALLET".equals(mode)) && pallet!=null
                && "PALLET".equals(stock.get("lpn_kind")) && number(stock,"lpn_positions")==1
                && cap.compareTo(decimal(stock,"quantity"))>=0 && cap.remainder(pallet).signum()==0) return new Pick("PALLET",cap);
        if (!"EACH".equals(selected) && (mixed || "CASE".equals(mode)) && carton!=null) {
            BigDecimal caseQuantity=cap.divideToIntegralValue(carton).multiply(carton);
            if (caseQuantity.signum()>0 && (!mixed || caseQuantity.compareTo(cap)==0)) return new Pick("CASE",caseQuantity);
        }
        if (mixed || "EACH".equals(mode)) {
            BigDecimal units=Boolean.TRUE.equals(demand.get("serial_controlled"))?cap.setScale(0,java.math.RoundingMode.DOWN):cap;
            if (units.signum()>0) return new Pick("EACH",units);
        }
        return null;
    }

    private static String reject(Map<String,Object> stock,Map<String,Object> demand,LocalDate ship) {
        if ("QUARANTINE".equals(stock.get("status"))) return "QUARANTINED";
        if (!"AVAILABLE".equals(stock.get("status"))) return "STOCK_STATUS_INELIGIBLE";
        if (Boolean.TRUE.equals(stock.get("count_locked"))) return "COUNT_LOCKED";
        if (Boolean.FALSE.equals(stock.get("allowed"))) return "ZONE_EXCLUDED";
        if (demand.get("lot_code")!=null && !demand.get("lot_code").equals(stock.get("lot_code"))) return "LOT_MISMATCH";
        LocalDate expiration=date(stock.get("expiration_date"));
        long shelf=number(demand,"min_shelf_life_days");
        if (expiration!=null && !expiration.isAfter(ship) || shelf>0 && (expiration==null || expiration.isBefore(ship.plusDays(shelf)))) {
            return "SHELF_LIFE";
        }
        if (!Boolean.TRUE.equals(stock.get("eligible"))) return "LOCATION_OR_POSITION_INELIGIBLE";
        if (decimal(stock,"allocatable_quantity").signum()==0) {
            return decimal(stock,"held_quantity").signum()>0?"INVENTORY_HELD":"INVENTORY_RESERVED";
        }
        return null;
    }

    private Map<Long,List<Map<String,Object>>> positions(Scope scope,List<Long> items,long strategy) {
        var positions=new LinkedHashMap<Long,List<Map<String,Object>>>();
        var rows=data.db.rows("""
                SELECT p.*,lpn.kind AS lpn_kind,COALESCE(w.pick_face,false) AS pick_face,COALESCE(w.revision,0) AS face_revision,
                       COALESCE(w.strategy_priority,c.priority,999) AS strategy_priority,
                       COALESCE(r.priority,999) AS zone_priority,r.allowed,
                       count(*) OVER (PARTITION BY p.lpn_id) AS lpn_positions,
                       EXISTS (SELECT 1 FROM inventory.count_location locked WHERE locked.location_id=p.location_id
                           AND locked.locked_at IS NOT NULL AND locked.released_at IS NULL) AS count_locked
                  FROM inventory.position p JOIN inventory.inventory_lpn lpn ON lpn.id=p.lpn_id
                  JOIN facility.location_master l ON l.id=p.location_id
                  LEFT JOIN config.location_profile c ON c.location_id=p.location_id
                  LEFT JOIN wave.allocation_rule r ON r.strategy_id=:strategy AND r.zone_id=l.zone_id
                  LEFT JOIN LATERAL (SELECT * FROM wave.pick_location w WHERE w.tenant_id=p.tenant_id
                      AND w.warehouse_id=p.warehouse_id AND w.location_id=p.location_id ORDER BY revision DESC LIMIT 1) w ON true
                 WHERE p.tenant_id=:tenant_id AND p.warehouse_id=:warehouse_id AND p.quantity>0
                """,scope,v("items",items,"strategy",strategy));
        var wanted=new HashSet<>(items);
        for (var row : rows) {
            long item=number(row,"item_id");
            if (wanted.contains(item)) positions.computeIfAbsent(item,ignored -> new ArrayList<>()).add(row);
        }
        return positions;
    }

    private Map<Long,Packaging> packaging(Scope scope,List<Long> items) {
        var result=new HashMap<Long,Packaging>();
        for (var row : data.db.rows("""
                SELECT p.item_id,max(u.base_factor) FILTER (WHERE p.kind='PALLET') AS pallet,
                    max(u.base_factor) FILTER (WHERE p.kind='CASE') AS carton
                  FROM master.item_packaging p JOIN master.item_uom u ON u.id=p.uom_id AND u.status='ACTIVE'
                 WHERE p.tenant_id=:tenant_id AND p.item_id IN (:items) AND p.status='ACTIVE' GROUP BY p.item_id
                """,scope,v("items",items))) {
            result.put(number(row,"item_id"),new Packaging((BigDecimal)row.get("pallet"),(BigDecimal)row.get("carton")));
        }
        return result;
    }
}
