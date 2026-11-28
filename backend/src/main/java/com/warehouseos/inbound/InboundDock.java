package com.warehouseos.inbound;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.inbound.InboundOrders.*;

@Service
@Profile("local")
class InboundDock {
    record Appointment(@NotNull @Positive Long dockLocationId, @NotBlank @Size(max = 80) String trailerReference,
            @NotNull OffsetDateTime startsAt, @NotNull OffsetDateTime endsAt) {}
    record Shipment(@NotBlank @Size(max = 80) String code, @NotBlank @Size(max = 80) String trailerReference,
            @Positive Long appointmentId, @Positive Long asnId) {}
    record Arrival(@NotNull @Positive Long dockLocationId) {}

    private static final String APPOINTMENT = "inbound.dock_appointment";
    private static final String SHIPMENT = "inbound.inbound_shipment";
    private final OpsDatabase db;
    private final InboundPolicy policy;

    InboundDock(OpsDatabase db, InboundPolicy policy) {
        this.db = db;
        this.policy = policy;
    }

    @Transactional
    public Map<String, Object> schedule(long tenant, long warehouse, Appointment input) {
        var scope = writer(tenant, warehouse);
        policy.requireLocation(scope, input.dockLocationId(), "DOCK");
        if (!input.startsAt().isBefore(input.endsAt())) throw invalid("The appointment must end after it starts.");
        if (db.count("""
                SELECT count(*) FROM inbound.dock_appointment
                 WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id AND status IN ('SCHEDULED','ARRIVED')
                   AND (dock_location_id = :dock OR trailer_reference = :trailer)
                   AND starts_at < :ends AND ends_at > :starts
                """, scope, v("dock", input.dockLocationId(), "trailer", code(input.trailerReference()),
                "starts", input.startsAt(), "ends", input.endsAt())) > 0) {
            throw conflict("The dock or trailer already has an overlapping appointment.");
        }
        var appointment = db.insert(APPOINTMENT, scope, v("dock_location_id", input.dockLocationId(),
                "trailer_reference", code(input.trailerReference()), "starts_at", input.startsAt(), "ends_at", input.endsAt(),
                "status", "SCHEDULED", "actor_id", db.actor()));
        db.audit("SCHEDULE", "dock_appointment", scope, null, appointment);
        return present(appointment);
    }

    @Transactional
    public Map<String, Object> shipment(long tenant, long warehouse, Shipment input) {
        var scope = writer(tenant, warehouse);
        String trailer = code(input.trailerReference());
        if (input.asnId() != null) requireStatus(db.find("inbound.asn", scope, input.asnId()), "OPEN", "PARTIAL");
        Long dock = null;
        if (input.appointmentId() != null) {
            var appointment = db.find(APPOINTMENT, scope, input.appointmentId());
            if (!"INBOUND".equals(appointment.get("direction"))) throw invalid("Choose an inbound appointment.");
            requireStatus(appointment, "SCHEDULED");
            if (!trailer.equals(appointment.get("trailer_reference"))) throw invalid("The shipment trailer must match the appointment.");
            dock = number(appointment, "dock_location_id");
            policy.requireLocation(scope, dock, "DOCK");
        }
        var shipment = db.insert(SHIPMENT, scope, v("appointment_id", input.appointmentId(), "asn_id", input.asnId(),
                "code", code(input.code()), "trailer_reference", trailer, "dock_location_id", dock,
                "status", "EXPECTED", "actor_id", db.actor()));
        db.audit("CREATE", "inbound_shipment", scope, null, shipment);
        return present(shipment);
    }

    @Transactional
    public Map<String, Object> arrive(long tenant, long warehouse, long id, String expected, Arrival input) {
        var scope = writer(tenant, warehouse);
        var before = db.find(SHIPMENT, scope, id);
        match(expected, number(before, "version"));
        requireStatus(before, "EXPECTED");
        long dock = input.dockLocationId();
        policy.requireLocation(scope, dock, "DOCK");
        if (db.count("""
                SELECT count(*) FROM inbound.dock_appointment WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND direction='OUTBOUND' AND status='ARRIVED' AND (dock_location_id=:dock OR trailer_reference=:trailer)
                """, scope, v("dock",dock,"trailer",before.get("trailer_reference")))>0
                || db.count("""
                SELECT count(*) FROM yard.trailer_visit v JOIN yard.trailer t ON t.id=v.trailer_id
                WHERE v.tenant_id=:tenant_id AND v.warehouse_id=:warehouse_id AND v.status='ARRIVED' AND t.code=:trailer
                """, scope, v("trailer",before.get("trailer_reference")))>0) {
            throw conflict("Outbound work already occupies this dock or trailer.");
        }
        if (before.get("asn_id") != null) requireStatus(db.find("inbound.asn", scope, number(before, "asn_id")), "OPEN", "PARTIAL");
        if (db.count("""
                SELECT count(*) FROM inbound.inbound_shipment WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                    AND status = 'ARRIVED' AND (dock_location_id = :dock OR trailer_reference = :trailer)
                """, scope, v("dock", dock, "trailer", before.get("trailer_reference"))) > 0) {
            throw conflict("The dock or trailer is currently occupied.");
        }
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        if (before.get("appointment_id") != null) {
            var appointment = db.find(APPOINTMENT, scope, number(before, "appointment_id"));
            requireStatus(appointment, "SCHEDULED");
            if (dock != number(appointment, "dock_location_id")) throw invalid("Choose the appointed dock.");
            var after = db.revise(APPOINTMENT, scope, appointment, v("status", "ARRIVED", "arrived_at", now));
            db.audit("ARRIVE", "dock_appointment", scope, appointment, after);
        } else if (db.count("""
                SELECT count(*) FROM inbound.dock_appointment
                WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id AND dock_location_id = :dock
                  AND status = 'SCHEDULED' AND starts_at <= :now AND ends_at > :now
                """, scope, v("dock", dock, "now", now)) > 0) {
            throw conflict("A scheduled appointment currently reserves this dock.");
        }
        var after = db.revise(SHIPMENT, scope, before, v("status", "ARRIVED", "arrived_at", now, "dock_location_id", dock));
        db.audit("ARRIVE", "inbound_shipment", scope, before, after);
        db.event("inbound_shipment.arrived", "inbound_shipment", scope, id, after);
        return present(after);
    }

    @Transactional
    public Map<String, Object> close(long tenant, long warehouse, long id, String expected, boolean appointment, boolean cancel) {
        var scope = writer(tenant, warehouse);
        String table = appointment ? APPOINTMENT : SHIPMENT;
        var before = db.find(table, scope, id);
        match(expected, number(before, "version"));
        if (appointment && !"INBOUND".equals(before.get("direction"))) throw invalid("Choose an inbound appointment.");
        requireStatus(before, appointment ? "SCHEDULED" : cancel ? "EXPECTED" : "ARRIVED");
        if (appointment && db.count("""
                SELECT count(*) FROM inbound.inbound_shipment WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                    AND appointment_id = :id AND status <> 'CANCELLED'
                """, scope, v("id", id)) > 0) throw conflict("Cancel the linked shipment first.");
        if (!cancel && db.count("""
                SELECT count(*) FROM inbound.receipt WHERE tenant_id = :tenant_id AND warehouse_id = :warehouse_id
                    AND shipment_id = :id AND status <> 'COMPLETED'
                """, scope, v("id", id)) > 0) throw conflict("Complete all open receipts on this shipment first.");
        if (!cancel && before.get("appointment_id") != null) {
            var linked = db.find(APPOINTMENT, scope, number(before, "appointment_id"));
            var after = db.revise(APPOINTMENT, scope, linked, v("status", "COMPLETED"));
            db.audit("COMPLETE", "dock_appointment", scope, linked, after);
        }
        var after = db.revise(table, scope, before, v("status", cancel ? "CANCELLED" : "COMPLETED"));
        db.audit(cancel ? "CANCEL" : "COMPLETE", appointment ? "dock_appointment" : "inbound_shipment", scope, before, after);
        return present(after);
    }

    private Scope writer(long tenant, long warehouse) {
        var scope = db.scope(tenant, warehouse, INBOUND_WRITE);
        db.lock(scope);
        return scope;
    }
}
