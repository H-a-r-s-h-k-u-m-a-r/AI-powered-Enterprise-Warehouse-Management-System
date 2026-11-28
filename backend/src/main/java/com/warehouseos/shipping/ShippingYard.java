package com.warehouseos.shipping;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.shipping.ShippingData.*;

@Service
@Profile("local")
class ShippingYard {
    private final ShippingData data;

    record Trailer(@NotBlank @Size(max=80) String code, @NotNull @Positive Long carrierId,
                   @NotBlank @Pattern(regexp="DRY|REEFER|FLATBED") String equipment,
                   @NotNull @Positive @Digits(integer=12,fraction=6) BigDecimal maxWeightG,
                   @NotNull @Positive @Digits(integer=30,fraction=6) BigDecimal maxVolumeMm3,
                   @NotNull @Positive @Digits(integer=10,fraction=6) BigDecimal lengthMm,
                   @NotNull @Positive @Digits(integer=10,fraction=6) BigDecimal widthMm,
                   @NotNull @Positive @Digits(integer=10,fraction=6) BigDecimal heightMm,
                   @NotNull Boolean hazmatAllowed, @NotNull Boolean palletAllowed) {}
    record Gate(@NotNull Boolean active) {}
    record Visit(@NotNull @Positive Long trailerId, @NotNull @Positive Long gateId,
                 @DecimalMin("-100") @DecimalMax("100") @Digits(integer=3,fraction=3) BigDecimal temperatureC) {}
    record Appointment(@NotNull @Positive Long visitId,@NotNull @Positive Long dockLocationId,
                       @NotNull OffsetDateTime startsAt,@NotNull OffsetDateTime endsAt) {}

    ShippingYard(ShippingData data) { this.data = data; }

    @Transactional
    public Map<String,Object> trailer(long tenant,long warehouse,Trailer input) {
        var scope=data.lock(tenant,warehouse,YARD);
        data.activeCarrier(scope,input.carrierId());
        if (input.maxVolumeMm3().compareTo(input.lengthMm().multiply(input.widthMm()).multiply(input.heightMm()))>0) {
            throw invalid("Usable trailer volume cannot exceed its internal dimensions.");
        }
        var trailer=data.add(TRAILER,scope,v("code",code(input.code()),"carrier_id",input.carrierId(),"equipment",input.equipment(),
                "max_weight_g",input.maxWeightG(),"max_volume_mm3",input.maxVolumeMm3(),"length_mm",input.lengthMm(),
                "width_mm",input.widthMm(),"height_mm",input.heightMm(),"hazmat_allowed",input.hazmatAllowed(),
                "pallet_allowed",input.palletAllowed(),"active",true));
        data.audit(scope,"REGISTER","trailer",null,trailer);
        return present(trailer);
    }

    @Transactional
    public Map<String,Object> gate(long tenant,long warehouse,long location,String expected,Gate input) {
        var scope=data.lock(tenant,warehouse,YARD);
        data.db.one("SELECT id FROM facility.location_master WHERE warehouse_id=:warehouse_id AND id=:id",
                scope,v("id",location),"Gate location");
        var current=data.db.optional("SELECT * FROM yard.gate WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND location_id=:id",
                scope,v("id",location));
        match(expected,current==null?0:number(current,"version"));
        var after=current==null?data.add("yard.gate",scope,v("location_id",location,"active",input.active()))
                :data.db.revise("yard.gate",scope,current,v("active",input.active()));
        data.audit(scope,"CONFIGURE","shipping_gate",current,after);
        return present(after);
    }

    Map<String,Object> requireGate(Scope scope,long id) {
        var row=data.db.find("yard.gate",scope,id);
        if (!enabled(row,"active")) throw conflict("Select an active gate in this warehouse.");
        return row;
    }

    @Transactional
    public JsonNode arrive(long tenant,long warehouse,String key,Visit input) {
        var scope=data.lock(tenant,warehouse,YARD);
        return data.db.replay(scope,"TRAILER_ARRIVAL",key,input,() -> {
            var trailer=data.db.find(TRAILER,scope,input.trailerId());
            if (!enabled(trailer,"active")) throw conflict("The trailer is inactive.");
            if (input.temperatureC()!=null && !"REEFER".equals(trailer.get("equipment"))) throw invalid("A set point requires reefer equipment.");
            data.activeCarrier(scope,number(trailer,"carrier_id"));
            requireGate(scope,input.gateId());
            if (data.db.count("""
                    SELECT count(*) FROM inbound.inbound_shipment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                       AND status='ARRIVED' AND trailer_reference=:trailer
                    """,scope,v("trailer",trailer.get("code")))>0) throw conflict("This trailer already has an active inbound visit.");
            var visit=data.add(VISIT,scope,v("trailer_id",input.trailerId(),"arrival_gate_id",input.gateId(),"temperature_c",input.temperatureC()));
            var gate=data.add("yard.gate_transaction",scope,v("visit_id",visit.get("id"),"gate_id",input.gateId(),"action","ARRIVE"));
            history(scope,number(visit,"id"),"ARRIVE",null,null);
            data.audit(scope,"ARRIVE","trailer_visit",null,visit);
            data.audit(scope,"ARRIVE","gate_transaction",null,gate);
            return visit;
        });
    }

    @Transactional
    public Map<String,Object> schedule(long tenant,long warehouse,Appointment input) {
        var scope=data.lock(tenant,warehouse,YARD);
        data.requireDock(scope,input.dockLocationId());
        var visit=data.db.find(VISIT,scope,input.visitId());
        status(visit,"ARRIVED");
        var trailer=data.db.find(TRAILER,scope,number(visit,"trailer_id"));
        if (!input.startsAt().isBefore(input.endsAt()) || !input.endsAt().isAfter(now())) throw invalid("Choose a currently usable dock interval.");
        var fields=v("dock",input.dockLocationId(),"trailer",trailer.get("code"),"starts",input.startsAt(),"ends",input.endsAt());
        if (data.db.count("""
                SELECT count(*) FROM inbound.dock_appointment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                   AND status IN ('SCHEDULED','ARRIVED') AND (dock_location_id=:dock OR trailer_reference=:trailer)
                   AND starts_at<:ends AND ends_at>:starts
                """,scope,fields)>0) throw conflict("The dock or trailer already has an overlapping appointment.");
        var result=data.add(APPOINTMENT,scope,v("dock_location_id",input.dockLocationId(),"trailer_reference",trailer.get("code"),
                "outbound_visit_id",input.visitId(),"direction","OUTBOUND","starts_at",input.startsAt(),"ends_at",input.endsAt(),"status","SCHEDULED"));
        history(scope,input.visitId(),"SCHEDULE",number(result,"id"),null);
        data.audit(scope,"SCHEDULE","outbound_appointment",null,result);
        return present(result);
    }

    @Transactional
    public Map<String,Object> appointment(long tenant,long warehouse,long id,String expected,boolean activate) {
        var scope=data.lock(tenant,warehouse,YARD);
        var before=data.current(APPOINTMENT,scope,id,expected);
        if (!"OUTBOUND".equals(before.get("direction"))) throw invalid("Choose an outbound dock appointment.");
        long visitId=number(before,"outbound_visit_id");
        var visit=data.db.find(VISIT,scope,visitId);
        status(visit,"ARRIVED");
        Map<String,Object> after;
        if (activate) {
            status(before,"SCHEDULED");
            long dock=number(before,"dock_location_id");
            data.requireDock(scope,dock);
            if (java.time.Instant.now().isBefore(instant(before.get("starts_at")))
                    || !java.time.Instant.now().isBefore(instant(before.get("ends_at")))) throw conflict("The appointment window is closed.");
            if (data.db.count("""
                    SELECT count(*) FROM inbound.inbound_shipment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                       AND status='ARRIVED' AND (dock_location_id=:dock OR trailer_reference=:trailer)
                    """,scope,v("dock",dock,"trailer",before.get("trailer_reference")))>0) throw conflict("Inbound work occupies this dock or trailer.");
            after=data.db.revise(APPOINTMENT,scope,before,v("status","ARRIVED","arrived_at",now()));
        } else {
            if (!java.util.List.of("SCHEDULED","ARRIVED").contains(before.get("status"))) throw conflict("This appointment is already closed.");
            if (data.db.count("""
                    SELECT count(*) FROM loading.load_header WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                        AND appointment_id=:id AND status IN ('OPEN','CLOSED')
                    """,scope,v("id",id))>0) throw conflict("Dispatch or cancel the active load before releasing the dock.");
            after=data.db.revise(APPOINTMENT,scope,before,v("status","ARRIVED".equals(before.get("status"))?"COMPLETED":"CANCELLED"));
        }
        history(scope,visitId,activate?"DOCK":"RELEASE_DOCK",id,null);
        data.audit(scope,activate?"DOCK":"RELEASE_DOCK","outbound_appointment",before,after);
        return present(after);
    }

    void history(Scope scope,long visit,String action,Long appointment,String notes) {
        data.add("yard.visit_history",scope,v("visit_id",visit,"action",action,"appointment_id",appointment,"notes",notes));
    }
}
