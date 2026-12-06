package com.warehouseos.wave;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.wave.WaveData.*;

@Service
@Profile("local")
public class WaveSettings {
    static final String STRATEGY = "wave.allocation_strategy";
    static final String POLICY = "wave.release_policy";
    static final String TEMPLATE = "wave.wave_template";

    public record Zone(@NotNull @Positive Long zoneId,@NotNull Boolean allowed,@NotNull @Min(1) @Max(999) Integer priority) {}
    public record Strategy(@NotBlank @Size(max=60) String code,@NotBlank @Pattern(regexp="FIFO|FEFO|LOCATION") String ordering,
            @NotBlank @Pattern(regexp="EACH|CASE|PALLET|MIXED") String packaging,@NotNull Boolean preferPickFace,
            @NotNull Boolean consolidate,@Size(max=100) List<@NotNull @Valid Zone> rules) {}
    public record ReleasePolicy(@NotBlank @Size(max=60) String code,@NotNull Boolean allowPartial,
            @NotBlank @Pattern(regexp="BLOCK|LEAVE_OPEN|BACKORDER") String shortageAction,@NotNull Boolean requirePickFace,
            @NotNull @Min(5) @Max(10080) Integer reservationMinutes,@NotNull Boolean allowReleasedCancel,@Positive Long backorderReasonId) {}
    record Template(@NotBlank @Size(max=60) String code,@NotNull @Positive Long strategyId,@NotNull @Positive Long policyId,
            @NotNull @Min(1) @Max(100) Integer maxOrders,@NotNull @Min(1) @Max(250) Integer maxLines,
            @Positive @Digits(integer=18,fraction=6) BigDecimal maxUnits,
            @Positive @Digits(integer=32,fraction=6) BigDecimal maxWeightG,@Positive @Digits(integer=32,fraction=6) BigDecimal maxVolumeMm3,
            @Size(max=24) String orderType,@Size(max=60) String route,@Size(max=60) String eventCode,@Size(max=60) String destination,
            @Size(max=16) String priority,LocalDate requestedShipDate,LocalDate lateShipDate,
            @NotNull @Min(-365) @Max(365) Integer startDays,@NotNull @Min(-365) @Max(365) Integer endDays) {}
    public record Location(@NotNull Boolean pickFace,@NotNull @Min(1) @Max(999) Integer strategyPriority) {}

    private final WaveData data;

    WaveSettings(WaveData data) { this.data=data; }

    @Transactional
    public Map<String,Object> strategy(long tenant,long warehouse,String version,Strategy input) {
        var scope=data.locked(tenant,warehouse,SETTINGS);
        validateStrategy(scope,input);
        var saved=version(scope,STRATEGY,input.code(),version,v("ordering",input.ordering(),"packaging",input.packaging(),
                "prefer_pick_face",input.preferPickFace(),"consolidate",input.consolidate()));
        for (var rule : input.rules()==null?List.<Zone>of():input.rules()) {
            var row=data.add("wave.allocation_rule",scope,v("strategy_id",saved.get("id"),"zone_id",rule.zoneId(),
                    "allowed",rule.allowed(),"priority",rule.priority()));
            data.db.audit("CONFIGURE","allocation_rule",scope,null,row);
        }
        return present(saved);
    }

    @Transactional
    public Map<String,Object> policy(long tenant,long warehouse,String version,ReleasePolicy input) {
        var scope=data.locked(tenant,warehouse,SETTINGS);
        validateRelease(scope,input);
        return present(version(scope,POLICY,input.code(),version,v("allow_partial",input.allowPartial(),
                "shortage_action",input.shortageAction(),"require_pick_face",input.requirePickFace(),"reservation_minutes",input.reservationMinutes(),
                "allow_released_cancel",input.allowReleasedCancel(),"backorder_reason_id",input.backorderReasonId())));
    }

    public static String policyCode(String code) {
        return requiredCode(code,60);
    }

    @Transactional(readOnly=true)
    public void validateDraft(long tenant,long warehouse,Strategy input) {
        validateStrategy(data.db.scope(tenant,warehouse,SETTINGS),input);
    }

    @Transactional(readOnly=true)
    public void validateDraft(long tenant,long warehouse,ReleasePolicy input) {
        validateRelease(data.db.scope(tenant,warehouse,SETTINGS),input);
    }

    private void validateStrategy(Scope scope,Strategy input) {
        policyCode(input.code());
        if (input.rules()==null || input.rules().isEmpty()) return;
        var zones=new HashSet<Long>();
        for (var rule : input.rules()) {
            if (!zones.add(rule.zoneId())) throw invalid("Select each allocation zone once.");
        }
        if (data.db.count("SELECT count(*) FROM facility.warehouse_zone WHERE warehouse_id=:warehouse_id AND id IN (:zones)",
                scope,v("zones",zones))!=zones.size()) throw invalid("Choose allocation zones in this warehouse.");
    }

    private void validateRelease(Scope scope,ReleasePolicy input) {
        policyCode(input.code());
        boolean backorder="BACKORDER".equals(input.shortageAction());
        if (backorder!=(input.backorderReasonId()!=null) || !input.allowPartial() && !"BLOCK".equals(input.shortageAction())) {
            throw invalid("Partial disposition needs partial release. Backordering requires an active OTHER reason.");
        }
        if (backorder && data.db.count("""
                SELECT count(*) FROM master.reason_code WHERE tenant_id=:tenant_id AND id=:id AND status='ACTIVE' AND transaction_type='OTHER'
                """,scope,v("id",input.backorderReasonId()))!=1) throw invalid("Choose an active OTHER reason.");
    }

    @Transactional
    public Map<String,Object> template(long tenant,long warehouse,String version,Template input) {
        var scope=data.locked(tenant,warehouse,SETTINGS);
        if (input.startDays()>input.endDays()) throw invalid("Template start must be on or before its end.");
        latest(scope,STRATEGY,input.strategyId());
        latest(scope,POLICY,input.policyId());
        var saved=version(scope,TEMPLATE,input.code(),version,v("strategy_id",input.strategyId(),"policy_id",input.policyId(),
                "max_orders",input.maxOrders(),"max_lines",input.maxLines(),"max_units",input.maxUnits(),
                "max_weight_g",input.maxWeightG(),"max_volume_mm3",input.maxVolumeMm3()));
        var rule=data.add("wave.wave_selection_rule",scope,v("template_id",saved.get("id"),"order_type",code(input.orderType()),
                "route_code",code(input.route()),"event_code",code(input.eventCode()),"destination_code",code(input.destination()),
                "priority",code(input.priority()),"requested_ship_date",input.requestedShipDate(),"late_ship_date",input.lateShipDate(),
                "start_days",input.startDays(),"end_days",input.endDays()));
        data.db.audit("CONFIGURE","wave_selection_rule",scope,null,rule);
        return present(saved);
    }

    @Transactional
    public Map<String,Object> location(long tenant,long warehouse,long location,String version,Location input) {
        var scope=data.locked(tenant,warehouse,SETTINGS);
        validateLocation(scope,location);
        var old=data.db.optional("""
                SELECT * FROM wave.pick_location WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND location_id=:id ORDER BY revision DESC LIMIT 1
                """,scope,v("id",location));
        long revision=old==null?0:number(old,"revision");
        match(version,revision);
        var row=data.add("wave.pick_location",scope,v("location_id",location,"revision",revision+1,
                "pick_face",input.pickFace(),"strategy_priority",input.strategyPriority()));
        data.db.audit("CONFIGURE","wave_pick_location",scope,old,row);
        return present(row);
    }

    @Transactional(readOnly=true)
    public void validateLocationDraft(long tenant,long warehouse,long location) {
        validateLocation(data.db.scope(tenant,warehouse,SETTINGS),location);
    }

    @Transactional
    public Map<String,Object> publishLocationDraft(long tenant,long warehouse,long location,String version,Location input) {
        var scope=data.locked(tenant,warehouse,SETTINGS);
        if (data.db.count("""
                SELECT count(*) FROM wave.wave_header w
                WHERE w.tenant_id=:tenant_id AND w.warehouse_id=:warehouse_id
                  AND (w.status IN ('PLANNING','PLANNED','RELEASING') OR (w.status='HELD' AND w.hold_from='PLANNED'))
                  AND EXISTS (SELECT 1 FROM wave.allocation_candidate c WHERE c.plan_id=w.active_plan_id AND c.location_id=:id)
                """,scope,v("id",location)) != 0 || data.db.count("""
                SELECT count(*) FROM replenishment.request WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND status='PLANNED' AND destination_location_id=:id
                """,scope,v("id",location)) != 0) {
            throw conflict("Resolve active plans and replenishment directed to this picking location before activation.");
        }
        return location(tenant,warehouse,location,version,input);
    }

    private void validateLocation(Scope scope,long location) {
        if (data.db.count("""
                SELECT count(*) FROM config.location_profile WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                    AND location_id=:id AND kind='STORAGE' AND status='ACTIVE'
                """,scope,v("id",location))!=1) throw invalid("Choose an active warehouse storage location.");
    }

    Map<String,Object> latest(Scope scope,String table,long id) {
        var row=data.db.find(table,scope,id);
        var latest=lookup(scope,table,(String)row.get("code"));
        if (number(latest,"id")!=id) throw conflict("A selected configuration revision has been superseded.");
        return row;
    }

    private Map<String,Object> lookup(Scope scope,String table,String code) {
        return data.db.optional("SELECT * FROM "+table+" WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id"
                +" AND code=:code ORDER BY revision DESC LIMIT 1",scope,v("code",code));
    }

    private Map<String,Object> version(Scope scope,String table,String code,String expected,Map<String,Object> fields) {
        String key=requiredCode(code,60);
        var before=lookup(scope,table,key);
        long old=before==null?0:number(before,"revision");
        match(expected,old);
        fields.putAll(v("code",key,"revision",old+1));
        var saved=data.add(table,scope,fields);
        data.db.audit("CONFIGURE",table.substring(table.indexOf('.')+1),scope,before,saved);
        return saved;
    }
}
