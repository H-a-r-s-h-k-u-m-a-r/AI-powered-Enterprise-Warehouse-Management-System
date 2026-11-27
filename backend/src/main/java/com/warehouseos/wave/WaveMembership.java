package com.warehouseos.wave;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.warehouseos.iam.Scope;
import com.warehouseos.outbound.OutboundEligibility;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.wave.WaveData.*;

@Service
@Profile("local")
class WaveMembership {
    static final String DEMAND = "wave.wave_demand";
    static final String ORDER_SOURCE = """
            (SELECT o.*,a.destination_code,r.route_code,p.rank AS priority_rank,
                 CASE WHEN e.id IS NULL OR e.order_version<>o.version OR e.policy_revision<>wp.revision
                         OR e.planning_date<>(statement_timestamp() AT TIME ZONE wp.time_zone)::date THEN 'UNEVALUATED'
                      WHEN e.eligible THEN 'ELIGIBLE' ELSE 'BLOCKED' END AS eligibility
              FROM outbound.outbound_order o JOIN outbound.order_priority p ON p.code=o.priority
              JOIN config.outbound_policy_effective wp ON wp.tenant_id=o.tenant_id AND wp.warehouse_id=o.warehouse_id
              LEFT JOIN LATERAL (SELECT * FROM outbound.order_address WHERE order_id=o.id ORDER BY order_version DESC LIMIT 1) a ON true
              LEFT JOIN outbound.order_route r ON r.order_id=o.id AND r.order_version=a.order_version
              LEFT JOIN LATERAL (SELECT * FROM outbound.order_eligibility_result WHERE order_id=o.id ORDER BY id DESC LIMIT 1) e ON true)
            """;
    private static final String LINE_SELECT = """
            SELECT l.*,f.version AS fulfillment_version,f.planned_quantity,f.allocated_quantity,
                   f.ordered_quantity-f.cancelled_quantity-f.split_quantity-f.allocated_quantity-f.planned_quantity
                       -COALESCE(b.quantity,0) AS open_quantity,
                   d.weight_g,d.length_mm*d.width_mm*d.height_mm AS volume_per_unit,
                   w.pick_mode,w.default_zone_id,i.serial_controlled
              FROM outbound.outbound_order_line l
              JOIN outbound.order_fulfillment f ON f.tenant_id=l.tenant_id AND f.warehouse_id=l.warehouse_id AND f.line_id=l.id
              JOIN master.item_master i ON i.id=l.item_id
              LEFT JOIN master.item_warehouse w ON w.tenant_id=l.tenant_id AND w.warehouse_id=l.warehouse_id AND w.item_id=l.item_id
              LEFT JOIN outbound.order_backorder b ON b.line_id=l.id AND b.status='OPEN'
              LEFT JOIN master.item_dimension d ON d.tenant_id=l.tenant_id AND d.item_id=l.item_id AND d.kind='EACH' AND d.status='ACTIVE'
             WHERE l.tenant_id=:tenant_id AND l.warehouse_id=:warehouse_id
            """;
    record Line(@NotNull @Positive Long lineId,@NotNull @Positive @Digits(integer=18,fraction=6) BigDecimal quantity) {}
    record Selection(@Size(max=100) List<@NotNull @Positive Long> orderIds,@Size(max=250) List<@NotNull @Valid Line> lines) {}
    record Create(@NotBlank @Size(max=80) String code,@Positive Long templateId,@Positive Long strategyId,
            @Positive Long policyId,@Size(max=500) String notes,Boolean autoSelect,@Valid Selection selection) {}
    record Settings(@Positive Long templateId,@Positive Long strategyId,@Positive Long policyId,@Size(max=500) String notes) {}
    record Workload(BigDecimal units,BigDecimal weight,BigDecimal volume) {}
    record Config(Map<String,Object> template,Map<String,Object> rule,Map<String,Object> strategy,Map<String,Object> policy) {}
    record PlanningInput(Config config,OutboundEligibility.PlanningContext context,List<Map<String,Object>> demand,Workload workload) {}

    private final WaveData data;
    private final WaveSettings settings;
    private final OutboundEligibility eligibility;

    WaveMembership(WaveData data,WaveSettings settings,OutboundEligibility eligibility) {
        this.data=data; this.settings=settings; this.eligibility=eligibility;
    }

    @Transactional
    public JsonNode create(long tenant,long warehouse,String key,Create input) {
        var scope=data.locked(tenant,warehouse,CREATE);
        return data.db.replay(scope,"WAVE_CREATE",key,input,() -> {
            var options=new Settings(input.templateId(),input.strategyId(),input.policyId(),input.notes());
            var selected=configuration(scope,options);
            var header=data.add(HEADER,scope,v("code",requiredCode(input.code(),80),"status","DRAFT",
                    "template_id",input.templateId(),"strategy_id",selected.strategy.get("id"),"policy_id",selected.policy.get("id"),
                    "notes",input.notes()));
            long id=number(header,"id");
            var context=eligibility.planningContext(scope);
            if (Boolean.TRUE.equals(input.autoSelect())) {
                if (selected.template==null || input.selection()!=null) throw invalid("Automatic selection requires a template and no explicit selection.");
                selectTemplate(scope,id,selected,context);
            } else if (input.selection()!=null) {
                addSelection(scope,id,selected,context,input.selection());
            }
            data.history(scope,null,header,"CREATE");
            data.emit(scope,"wave.created",header,Map.of());
            return present(header);
        });
    }

    @Transactional
    public Map<String,Object> configure(long tenant,long warehouse,long wave,String version,Settings input) {
        var scope=data.locked(tenant,warehouse,CREATE);
        var header=editable(data.current(scope,wave,version));
        var config=configuration(scope,input);
        var context=eligibility.planningContext(scope);
        var demand=demands(scope,wave);
        var headers=new java.util.HashSet<Long>();
        for (var row : demand) {
            long order=number(row,"order_id");
            if (headers.add(order)) checkOrder(scope,order(scope,order),config,context);
        }
        capacity(config,demand);
        return present(data.change(scope,header,"CONFIGURE",v("status","DRAFT","active_plan_id",null,
                "template_id",input.templateId(),"strategy_id",config.strategy.get("id"),"policy_id",config.policy.get("id"),"notes",input.notes())));
    }

    @Transactional
    public Map<String,Object> add(long tenant,long warehouse,long wave,String version,Selection input) {
        var scope=data.locked(tenant,warehouse,CREATE);
        var header=editable(data.current(scope,wave,version));
        addSelection(scope,wave,configuration(scope,header),eligibility.planningContext(scope),input);
        return present(data.change(scope,header,"ADD_DEMAND",v("status","DRAFT","active_plan_id",null)));
    }

    @Transactional
    public Map<String,Object> remove(long tenant,long warehouse,long wave,long demand,String version) {
        var scope=data.locked(tenant,warehouse,CREATE);
        var header=editable(data.current(scope,wave,version));
        var before=data.db.one("""
                SELECT * FROM wave.wave_demand WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND wave_id=:wave AND id=:id AND active
                """,scope,v("wave",wave,"id",demand),"Active wave demand");
        var next=data.db.one("UPDATE wave.wave_demand SET active=false WHERE id=:id RETURNING *",scope,v("id",demand),"Wave demand");
        data.db.audit("REMOVE","wave_demand",scope,before,next);
        return present(data.change(scope,header,"REMOVE_DEMAND",v("status","DRAFT","active_plan_id",null)));
    }

    Config configuration(Scope scope,Map<String,Object> header) {
        return configuration(scope,new Settings(id(header,"template_id"),id(header,"strategy_id"),id(header,"policy_id"),null));
    }

    private Config configuration(Scope scope,Settings input) {
        var template=input.templateId()==null?null:settings.latest(scope,WaveSettings.TEMPLATE,input.templateId());
        var rule=template==null?null:data.db.one("""
                SELECT * FROM wave.wave_selection_rule WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND template_id=:template
                """,scope,v("template",input.templateId()),"Template selection rule");
        Long strategy=template==null?input.strategyId():id(template,"strategy_id");
        Long policy=template==null?input.policyId():id(template,"policy_id");
        if (strategy==null || policy==null) throw invalid("Choose an allocation strategy and release policy, or a template.");
        if (input.strategyId()!=null && !strategy.equals(input.strategyId()) || input.policyId()!=null && !policy.equals(input.policyId())) {
            throw invalid("The selected template pins its own strategy and release policy.");
        }
        return new Config(template,rule,settings.latest(scope,WaveSettings.STRATEGY,strategy),settings.latest(scope,WaveSettings.POLICY,policy));
    }

    private void addSelection(Scope scope,long wave,Config config,OutboundEligibility.PlanningContext context,Selection input) {
        var rows=new LinkedHashMap<Long,Map<String,Object>>();
        List<Long> orders=input.orderIds()==null?List.of():input.orderIds();
        if (new HashSet<>(orders).size()!=orders.size()) throw invalid("Select each order once.");
        for (long id : orders) {
            var selected=order(scope,id);
            checkOrder(scope,selected,config,context);
            var lines=orderLines(scope,id).stream().filter(WaveMembership::open).toList();
            if (lines.isEmpty()) throw conflict("A selected order has no open line demand.");
            for (var row : lines) select(scope,rows,row,decimal(row,"open_quantity"));
        }
        for (var line : input.lines()==null?List.<Line>of():input.lines()) {
            var row=data.db.one(LINE_SELECT+" AND l.id=:id",scope,v("id",line.lineId()),"Order line");
            var selected=order(scope,number(row,"order_id"));
            checkOrder(scope,selected,config,context);
            select(scope,rows,row,line.quantity());
        }
        if (rows.isEmpty()) throw invalid("Select at least one order or line.");
        var existing=demands(scope,wave);
        var present=new HashSet<Long>();
        existing.forEach(row -> present.add(number(row,"id")));
        if (rows.keySet().stream().anyMatch(present::contains)) throw conflict("Demand is already present in this wave.");
        var all=new ArrayList<>(existing);
        all.addAll(rows.values());
        capacity(config,all);
        for (var row : rows.values()) persist(scope,wave,row);
    }

    private void selectTemplate(Scope scope,long wave,Config config,OutboundEligibility.PlanningContext context) {
        var candidates=data.db.rows("SELECT r.* FROM "+ORDER_SOURCE+" r WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id"
                +" AND status='OPEN' ORDER BY priority_rank,requested_ship_date,id LIMIT 500",scope,Map.of());
        var chosen=new ArrayList<Map<String,Object>>();
        for (var order : candidates) {
            if (!matches(order,config.rule,context.today()) || !eligibility.planningBlocks(scope,order,context).isEmpty()) continue;
            var additions=orderLines(scope,number(order,"id")).stream().filter(WaveMembership::open)
                    .filter(row -> eligibility.lineConfigurationBlock(scope,row)==null).toList();
            if (additions.isEmpty()) continue;
            for (var row : additions) row.put("demand_quantity",row.get("open_quantity"));
            var combined=new ArrayList<>(chosen);
            combined.addAll(additions);
            try { capacity(config,combined); }
            catch (ResponseStatusException overLimit) { continue; }
            chosen=combined;
        }
        if (chosen.isEmpty()) throw conflict("No valid order demand fits the template.");
        for (var row : chosen) persist(scope,wave,row);
    }

    private void select(Scope scope,Map<Long,Map<String,Object>> rows,Map<String,Object> line,BigDecimal quantity) {
        if (!open(line) || quantity.compareTo(decimal(line,"open_quantity"))>0) throw conflict("Selected quantity exceeds current open demand.");
        if (Boolean.TRUE.equals(line.get("serial_controlled")) && quantity.stripTrailingZeros().scale()>0) {
            throw invalid("Select whole base units for serialized stock.");
        }
        var blocked=eligibility.lineConfigurationBlock(scope,line);
        if (blocked!=null) throw conflict(blocked);
        line.put("demand_quantity",quantity);
        if (rows.putIfAbsent(number(line,"id"),line)!=null) throw invalid("Choose a line once, either directly or through its order.");
    }

    private void persist(Scope scope,long wave,Map<String,Object> line) {
        long order=number(line,"order_id"), id=number(line,"id");
        var keys=v("wave",wave,"order",order,"line",id);
        var input=data.actor();
        input.putAll(keys);
        data.db.execute("""
                INSERT INTO wave.wave_order (tenant_id,warehouse_id,wave_id,order_id,actor_id,correlation_id)
                    VALUES (:tenant_id,:warehouse_id,:wave,:order,:actor_id,:correlation_id)
                    ON CONFLICT (tenant_id,warehouse_id,wave_id,order_id) DO NOTHING
                """,scope,input);
        var before=data.db.optional("""
                SELECT * FROM wave.wave_demand WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND wave_id=:wave AND line_id=:line
                """,scope,keys);
        Map<String,Object> after;
        if (before==null) after=data.add(DEMAND,scope,v("wave_id",wave,"order_id",order,"line_id",id,"quantity",line.get("demand_quantity")));
        else {
            keys.put("quantity",line.get("demand_quantity"));
            after=data.db.one("""
                    UPDATE wave.wave_demand SET active=true,quantity=:quantity
                     WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND wave_id=:wave AND line_id=:line RETURNING *
                    """,scope,keys,"Wave demand");
        }
        data.db.audit("SELECT","wave_demand",scope,before,after);
    }

    PlanningInput input(Scope scope,Map<String,Object> header) {
        var config=configuration(scope,header);
        var context=eligibility.planningContext(scope);
        var rows=demands(scope,number(header,"id"));
        if (rows.isEmpty()) throw conflict("Select wave demand before planning.");
        return new PlanningInput(config,context,rows,capacity(config,rows));
    }

    List<Map<String,Object>> demands(Scope scope,long wave) {
        return data.db.rows("""
                SELECT l.*,d.id AS wave_demand_id,d.quantity AS demand_quantity,
                       o.version AS order_version,o.requested_ship_date,
                       o.late_ship_date,o.priority_rank
                  FROM ("""+" "+LINE_SELECT+") l JOIN wave.wave_demand d ON d.line_id=l.id "
                +" JOIN "+ORDER_SOURCE+" o ON o.id=l.order_id "
                +" WHERE d.tenant_id=:tenant_id AND d.warehouse_id=:warehouse_id AND d.wave_id=:wave AND d.active "
                +" ORDER BY o.priority_rank, o.requested_ship_date, o.id, l.id",scope,v("wave",wave));
    }

    Map<String,Object> order(Scope scope,long id) {
        return data.db.one("SELECT r.* FROM "+ORDER_SOURCE+" r WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id",
                scope,v("id",id),"Order in this warehouse");
    }

    List<Map<String,Object>> orderLines(Scope scope,long id) {
        return data.db.rows(LINE_SELECT+" AND l.order_id=:id ORDER BY l.id",scope,v("id",id));
    }

    List<String> blocks(Scope scope,Map<String,Object> order,Config config,OutboundEligibility.PlanningContext context) {
        var reasons=new ArrayList<>(eligibility.planningBlocks(scope,order,context));
        if (!matches(order,config.rule,context.today())) reasons.add("TEMPLATE_SELECTION_MISMATCH");
        return reasons;
    }

    private void checkOrder(Scope scope,Map<String,Object> order,Config config,OutboundEligibility.PlanningContext context) {
        var reasons=blocks(scope,order,config,context);
        if (!reasons.isEmpty()) throw conflict("Order "+order.get("code")+" is blocked: "+String.join(", ",reasons)+".");
    }

    String currentLineBlock(Scope scope,Map<String,Object> line) {
        if (!open(line) || decimal(line,"demand_quantity").compareTo(decimal(line,"open_quantity"))>0) return "ORDER_DEMAND_CHANGED";
        return eligibility.lineConfigurationBlock(scope,line);
    }

    static boolean open(Map<String,Object> line) {
        return "OPEN".equals(line.get("status")) && decimal(line,"open_quantity").signum()>0;
    }

    private static boolean matches(Map<String,Object> order,Map<String,Object> rule,LocalDate today) {
        if (rule==null) return true;
        for (String column : List.of("order_type","route_code","event_code","destination_code","priority","requested_ship_date","late_ship_date")) {
            if (rule.get(column)!=null && !rule.get(column).equals(order.get(column))) return false;
        }
        var ship=date(order.get("requested_ship_date"));
        return !ship.isBefore(today.plusDays(number(rule,"start_days"))) && !ship.isAfter(today.plusDays(number(rule,"end_days")));
    }

    private static Workload capacity(Config config,List<Map<String,Object>> rows) {
        var template=config.template;
        int maxOrders=template==null?100:((Number)template.get("max_orders")).intValue();
        int maxLines=template==null?250:((Number)template.get("max_lines")).intValue();
        if (rows.size()>maxLines || rows.stream().map(row -> row.get("order_id")).distinct().count()>maxOrders) {
            throw conflict("Selected demand exceeds wave order or line capacity.");
        }
        BigDecimal units=BigDecimal.ZERO,weight=BigDecimal.ZERO,volume=BigDecimal.ZERO;
        boolean measured=true;
        for (var row : rows) {
            var quantity=decimal(row,"demand_quantity");
            units=units.add(quantity);
            if (row.get("weight_g")==null) measured=false;
            else {
                weight=weight.add(quantity.multiply(decimal(row,"weight_g")));
                volume=volume.add(quantity.multiply(decimal(row,"volume_per_unit")));
            }
        }
        if (template!=null) {
            if (!measured && (template.get("max_weight_g")!=null || template.get("max_volume_mm3")!=null)) {
                throw conflict("Active EACH measurements are required for capacity-limited demand.");
            }
            limit(units,(BigDecimal)template.get("max_units"),"units");
            limit(weight,(BigDecimal)template.get("max_weight_g"),"weight");
            limit(volume,(BigDecimal)template.get("max_volume_mm3"),"volume");
        }
        if (units.precision()-units.scale()>18 || weight.precision()-weight.scale()>32 || volume.precision()-volume.scale()>32) {
            throw conflict("The total exceeds the supported planning quantity precision.");
        }
        return new Workload(units,measured?weight.setScale(6,java.math.RoundingMode.HALF_UP):null,
                measured?volume.setScale(6,java.math.RoundingMode.HALF_UP):null);
    }

    private static void limit(BigDecimal measured,BigDecimal limit,String label) {
        if (limit!=null && measured.compareTo(limit)>0) throw conflict("Selected demand exceeds template "+label+" capacity.");
    }

    private static Map<String,Object> editable(Map<String,Object> row) {
        if (!List.of("DRAFT","PLANNED","PLAN_FAILED","RELEASE_FAILED").contains(row.get("status"))) {
            throw conflict("This wave no longer accepts membership changes.");
        }
        return row;
    }
}
