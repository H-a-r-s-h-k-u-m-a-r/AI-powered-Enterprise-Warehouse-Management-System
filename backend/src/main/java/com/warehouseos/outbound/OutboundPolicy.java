package com.warehouseos.outbound;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import com.warehouseos.shipping.ActiveLoadPolicyGuard;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.outbound.OutboundData.*;

@Service
@Profile("local")
public class OutboundPolicy {
    public record Settings(@NotBlank @Size(max=64) String timeZone,@NotNull @Min(0) @Max(365) Integer planningDays,
            @NotNull Boolean requireRoute,@NotNull @Min(1) @Max(99) Integer maxPriorityRank,
            @NotBlank @Pattern(regexp="BLOCK|WARN") String lateShipAction,@NotNull Boolean allowPartial,
            @NotBlank @Pattern(regexp="BLOCK|PARTIAL|BACKORDER") String shortageAction,@NotNull Boolean allowSplit,
            @Min(0) @Max(365) Integer cancellationDaysBeforeShip,@NotNull Boolean allowBackorder,
            @NotNull @Min(1) @Max(3650) Integer ageWarningDays,
            @Size(max=25) List<@NotBlank @Size(max=60) String> eventCodes) {}

    private final OpsDatabase db;
    private final OutboundData data;
    private record Normalized(String zone, List<String> events) {}

    OutboundPolicy(OpsDatabase db,OutboundData data) { this.db=db; this.data=data; }

    Map<String,Object> current(Scope scope) {
        var row = db.optional("""
                SELECT * FROM config.outbound_policy_effective WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                """,scope,Map.of());
        return row!=null ? row : v("revision",0L,"time_zone","UTC","planning_days",7,"require_route",false,"max_priority_rank",99,
                "late_ship_action","BLOCK","allow_partial",false,"shortage_action","BLOCK","allow_split",true,
                "cancellation_days_before_ship",null,"allow_backorder",true,"age_warning_days",7,"event_codes","");
    }

    @Transactional(readOnly=true)
    public Map<String,Object> read(long tenant,long warehouse) { return present(current(db.scope(tenant,warehouse,READ))); }

    @Transactional
    public Map<String,Object> write(long tenant,long warehouse,String version,Settings input) {
        var scope = data.lock(tenant,warehouse,POLICY);
        var before = current(scope);
        long revision = number(before,"revision");
        match(version,revision);
        var normalized = normalize(scope,input);
        ActiveLoadPolicyGuard.check(db,scope);
        var after = db.insert("config.outbound_policy",scope,v("revision",revision+1,"time_zone",normalized.zone(),"planning_days",input.planningDays(),
                "require_route",input.requireRoute(),"max_priority_rank",input.maxPriorityRank(),"late_ship_action",input.lateShipAction(),
                "allow_partial",input.allowPartial(),"shortage_action",input.shortageAction(),"allow_split",input.allowSplit(),
                "cancellation_days_before_ship",input.cancellationDaysBeforeShip(),"allow_backorder",input.allowBackorder(),
                "age_warning_days",input.ageWarningDays(),"event_codes",String.join(",",normalized.events()),"actor_id",db.actor()));
        data.change(scope,"CONFIGURE","outbound_policy",null,after);
        return present(after);
    }

    @Transactional(readOnly=true)
    public void validateDraft(long tenant, long warehouse, Settings input) {
        normalize(db.scope(tenant,warehouse,POLICY),input);
    }

    private Normalized normalize(Scope scope, Settings input) {
        String zone;
        try {
            zone = ZoneId.of(input.timeZone().strip()).getId();
            if (!ZoneId.getAvailableZoneIds().contains(zone) && !"UTC".equals(zone)) throw invalid("Choose an IANA warehouse time zone.");
            if (db.count("SELECT count(*) FROM pg_timezone_names WHERE name=:zone",scope,v("zone",zone))!=1) {
                throw invalid("This time zone is unavailable in PostgreSQL.");
            }
        } catch (DateTimeException invalidZone) {
            throw invalid("Choose an IANA warehouse time zone.");
        }
        if ("PARTIAL".equals(input.shortageAction()) && !input.allowPartial()
                || "BACKORDER".equals(input.shortageAction()) && !input.allowBackorder()) {
            throw invalid("Enable the corresponding partial or backorder behavior for this shortage policy.");
        }
        var events = input.eventCodes()==null ? List.<String>of() : input.eventCodes().stream().map(OutboundData::code).sorted().toList();
        if (new HashSet<>(events).size()!=events.size() || events.stream().anyMatch(e -> !e.matches("[A-Z0-9][A-Z0-9._-]{0,59}"))) {
            throw invalid("Supply distinct valid seasonal event codes.");
        }
        return new Normalized(zone,events);
    }

    static LocalDate localDate(Map<String,Object> policy) {
        return now().atZoneSameInstant(ZoneId.of((String)policy.get("time_zone"))).toLocalDate();
    }
}
