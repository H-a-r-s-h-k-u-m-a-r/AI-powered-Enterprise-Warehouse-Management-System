package com.warehouseos.shipping;

import java.util.List;
import java.util.Map;
import java.util.Objects;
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
class ShippingTransport {
    private final ShippingData data;
    private final ShippingVerification verification;
    private final ShippingYard yard;

    record Document(@NotNull @Positive Long loadId,@Positive Long shipmentId,
                    @NotBlank @Pattern(regexp="LOAD_MANIFEST|CARTON_MANIFEST|PACKING_LIST|SHIPMENT_SUMMARY|DISPATCH_SUMMARY|BILL_OF_LADING_DRAFT")
                    String documentType) {}
    record Departure(@NotNull @Positive Long gateId,@Size(max=80) String seal) {}
    record Evidence(List<Map<String,Object>> shipments,List<Map<String,Object>> cartons,List<Map<String,Object>> lines,String digest) {}

    ShippingTransport(ShippingData data,ShippingVerification verification,ShippingYard yard) {
        this.data=data;this.verification=verification;this.yard=yard;
    }

    @Transactional
    public JsonNode document(long tenant,long warehouse,String key,Document input) {
        var scope=data.lock(tenant,warehouse,DOCUMENTS);
        return data.db.replay(scope,"SHIPPING_DOCUMENT",key,input,() -> {
            var load=data.db.find(LOAD,scope,input.loadId());
            if ("CANCELLED".equals(load.get("status"))) throw conflict("Choose active or dispatched shipping work.");
            if ("LOAD_MANIFEST".equals(input.documentType()) && input.shipmentId()!=null) throw invalid("A load manifest covers the entire load.");
            boolean dispatchSummary="DISPATCH_SUMMARY".equals(input.documentType());
            var departure=data.db.optional("SELECT * FROM transport.dispatch WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND load_id=:id",
                    scope,v("id",input.loadId()));
            if (dispatchSummary && departure==null) throw conflict("A dispatch summary requires recorded departure.");
            var facts=evidence(scope,load,input.shipmentId());
            long revision=data.db.count("""
                    SELECT COALESCE(max(revision),0) FROM transport.document WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                      AND load_id=:load AND shipment_id IS NOT DISTINCT FROM CAST(:ship AS bigint) AND document_type=:type
                    """,scope,v("load",input.loadId(),"ship",input.shipmentId(),"type",input.documentType()))+1;
            var result=data.add("transport.document",scope,v("load_id",input.loadId(),"shipment_id",input.shipmentId(),
                    "document_type",input.documentType(),"revision",revision,"load_version",load.get("version"),
                    "evidence_digest",facts.digest(),"content",render(scope,load,departure,input.documentType(),revision,facts)));
            data.audit(scope,"GENERATE","shipping_document",null,result);
            return result;
        });
    }

    @Transactional
    public JsonNode dispatch(long tenant,long warehouse,long id,String expected,String key,Departure input) {
        var scope=data.lock(tenant,warehouse,DISPATCH);
        return data.db.replay(scope,"TRAILER_DISPATCH",key,v("load",id,"departure",input),() -> {
            var load=data.current(LOAD,scope,id,expected);
            var closure=verification.requireClosure(scope,load);
            var dock=data.dock(scope,load);
            yard.requireGate(scope,input.gateId());
            var policy=data.policy(scope);
            if (verification.hasOpenException(scope,id,null)) throw conflict("Resolve shipping exceptions before gate departure.");
            if (closure.get("seal_id")!=null) {
                var seal=data.db.find("yard.trailer_seal",scope,number(closure,"seal_id"));
                if (input.seal()==null || !code(input.seal()).equals(seal.get("code"))) throw invalid("Scan the current recorded seal.");
            } else if (policy.requireSeal()) {
                throw conflict("The current policy requires a seal before departure.");
            }
            var evidence=evidence(scope,load,null);
            if (evidence.shipments().isEmpty() || evidence.shipments().stream().anyMatch(row->!"CONFIRMED".equals(row.get("status"))
                    || row.get("confirmation_id")==null) || evidence.cartons().stream().anyMatch(row->!"SHIPPED".equals(row.get("status")))) {
                throw conflict("Confirm every shipment and carton before departure.");
            }
            var manifest=data.db.optional("""
                    SELECT * FROM transport.document WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND load_id=:id
                      AND shipment_id IS NULL AND document_type='LOAD_MANIFEST' ORDER BY revision DESC LIMIT 1
                    """,scope,v("id",id));
            if (policy.requireManifest() && (manifest==null || !manifest.get("evidence_digest").equals(evidence.digest()))) {
                throw conflict("Generate a current load manifest after all shipment confirmations.");
            }
            long visit=number(dock.visit(),"id"),appointment=number(dock.appointment(),"id");
            var past=now();
            var departure=data.add("transport.dispatch",scope,v("load_id",id,"visit_id",visit,
                    "closure_id",closure.get("id"),"gate_id",input.gateId(),"carrier_id",load.get("carrier_id"),
                    "trailer_id",dock.trailer().get("id"),"route_code",load.get("route_code"),"departed_at",past,
                    "manifest_id",manifest==null?null:manifest.get("id")));
            var gate=data.add("yard.gate_transaction",scope,v("visit_id",visit,"gate_id",input.gateId(),"action","DEPART"));
            var moved=data.db.revise(VISIT,scope,dock.visit(),v("status","DEPARTED"));
            var released=data.db.revise(APPOINTMENT,scope,dock.appointment(),v("status","COMPLETED"));
            var after=data.db.revise(LOAD,scope,load,v("status","DISPATCHED"));
            data.audit(scope,"DEPART","dispatch",null,departure);
            data.audit(scope,"DEPART","gate_transaction",null,gate);
            data.audit(scope,"DEPART","trailer_visit",dock.visit(),moved);
            data.audit(scope,"RELEASE","outbound_appointment",dock.appointment(),released);
            data.audit(scope,"DISPATCH","load",load,after);
            yard.history(scope,visit,"DEPART",appointment,null);
            for (var shipment:verification.shipments(scope,id)) data.history(scope,shipment,"DISPATCH",null);
            var event=present(departure);
            event.put("shipment_ids",evidence.shipments().stream().map(row->row.get("id").toString()).toList());
            data.event(scope,"trailer.dispatched","dispatch",number(departure,"id"),event);
            return event;
        });
    }

    private Evidence evidence(Scope scope,Map<String,Object> load,Long picked) {
        var fields=v("load",load.get("id"),"ship",picked);
        var shipments=data.db.rows("""
                SELECT s.id,s.code,s.status,s.priority,s.starts_at,s.ends_at,c.id AS confirmation_id,c.created_at AS confirmed_at
                FROM loading.load_shipment m JOIN shipping.shipment s ON s.id=m.shipment_id
                LEFT JOIN shipping.confirmation c ON c.shipment_id=s.id
                WHERE m.tenant_id=:tenant_id AND m.warehouse_id=:warehouse_id AND m.load_id=:load AND m.active
                   AND (CAST(:ship AS bigint) IS NULL OR s.id=:ship) ORDER BY s.id
                """,scope,fields);
        if (picked!=null && shipments.size()!=1) throw invalid("The requested shipment is outside this load.");
        var cartons=data.db.rows("""
                SELECT a.id,a.shipment_id,a.status,lpn.code AS carton_code,a.quantity,a.weight_g,a.volume_mm3
                FROM loading.assignment a JOIN packing.carton b ON b.id=a.carton_id JOIN inventory.inventory_lpn lpn ON lpn.id=b.lpn_id
                WHERE a.tenant_id=:tenant_id AND a.warehouse_id=:warehouse_id AND a.load_id=:load AND a.status<>'REMOVED'
                   AND (CAST(:ship AS bigint) IS NULL OR a.shipment_id=:ship) ORDER BY a.id
                """,scope,fields);
        var lines=data.db.rows("""
                SELECT a.shipment_id,lpn.code AS carton_code,o.code AS order_code,line.line_reference,line.item_code,line.base_uom,
                       s.quantity,c.id AS confirmation_line_id
                FROM loading.assignment a JOIN shipping.shipment_line s ON s.membership_id=a.membership_id
                JOIN packing.carton b ON b.id=a.carton_id JOIN inventory.inventory_lpn lpn ON lpn.id=b.lpn_id
                JOIN outbound.outbound_order o ON o.id=s.order_id JOIN outbound.outbound_order_line line ON line.id=s.line_id
                LEFT JOIN shipping.confirmation_line c ON c.shipment_line_id=s.id
                WHERE a.tenant_id=:tenant_id AND a.warehouse_id=:warehouse_id AND a.load_id=:load AND a.status<>'REMOVED'
                   AND (CAST(:ship AS bigint) IS NULL OR a.shipment_id=:ship) ORDER BY a.id,s.id
                """,scope,fields);
        return new Evidence(shipments,cartons,lines,data.db.fingerprint(v("load_revision",load.get("version"),
                "shipments",shipments,"cartons",cartons,"lines",lines)));
    }

    private String render(Scope scope,Map<String,Object> load,Map<String,Object> departure,String type,long revision,Evidence facts) {
        var visit=data.db.find(VISIT,scope,number(load,"visit_id"));
        var trailer=data.db.find(TRAILER,scope,number(visit,"trailer_id"));
        var carrier=data.db.one("SELECT code,name FROM master.carrier_master WHERE tenant_id=:tenant_id AND id=:id",
                scope,v("id",load.get("carrier_id")),"Carrier");
        var text=new StringBuilder("WarehouseOS internal ").append(type.toLowerCase(java.util.Locale.ROOT).replace('_',' '))
                .append("\nRevision ").append(revision).append("\nInternal warehouse record • No carrier certification\n\n")
                .append("Load ").append(load.get("code")).append(" · Trailer ").append(trailer.get("code"))
                .append(" · Carrier ").append(carrier.get("code")).append(" · Destination ").append(load.get("destination_code"))
                .append(" · Service ").append(load.get("service_level")).append("\n");
        if (load.get("route_code")!=null) text.append("Route ").append(load.get("route_code")).append("\n");
        var seal=data.db.optional("""
                SELECT s.code FROM loading.closure c JOIN yard.trailer_seal s ON s.id=c.seal_id
                WHERE c.tenant_id=:tenant_id AND c.warehouse_id=:warehouse_id AND c.load_id=:load
                  AND c.load_version=:version
                """,scope,v("load",load.get("id"),"version",number(load,"version")-("DISPATCHED".equals(load.get("status"))?1:0)));
        if (seal!=null) text.append("Seal ").append(seal.get("code")).append('\n');
        if (departure!=null) text.append("Recorded gate departure ").append(present(departure).get("departed_at")).append("\n");
        for (var shipment:facts.shipments()) {
            text.append("Shipment ").append(shipment.get("code")).append(" · ").append(shipment.get("status"));
            if (shipment.get("confirmation_id")!=null) text.append(" · Confirmation ").append(shipment.get("confirmation_id"));
            text.append('\n');
        }
        for (var carton:facts.cartons()) text.append("Carton ").append(carton.get("carton_code")).append(" · ")
                .append(carton.get("status")).append(" · Gross ").append(present(carton).get("weight_g")).append(" g\n");
        for (var line:facts.lines()) text.append(line.get("carton_code")).append(" | ").append(line.get("order_code")).append('/')
                .append(line.get("line_reference")).append(" | ").append(line.get("item_code")).append(" | ")
                .append(present(line).get("quantity")).append(' ').append(line.get("base_uom")).append('\n');
        return text.toString();
    }
}
