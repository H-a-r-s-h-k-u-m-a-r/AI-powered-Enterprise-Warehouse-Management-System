package com.warehouseos.shipping;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.inbound.OpsDatabase;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.shipping.ShippingData.*;

@RestController
@Profile("local")
@RequestMapping(ShippingData.ROOT)
class ShippingRead {
    record Filters(@Size(max=100) String q,@Size(max=40) String status,@Positive Long parent) {}

    private enum Resource {
        DASHBOARD("dashboard", """
            (SELECT min(id) AS id,tenant_id,warehouse_id,status,count(*) AS shipments,
                    sum(staged_quantity) AS staged_quantity,sum(loaded_quantity) AS loaded_quantity,sum(shipped_quantity) AS shipped_quantity
             FROM shipping.shipment_progress GROUP BY tenant_id,warehouse_id,status)
            ""","status","status",null),
        SHIPMENTS("shipments","shipping.shipment_progress","code,carrier_code,route_code,destination_code,service_level,status","status","load_id"),
        ORDERS("order-progress","shipping.order_progress","code,status","status",null),
        LINES("shipment-lines","""
            (SELECT s.*,o.code AS order_code,l.line_reference,l.item_code,l.base_uom,m.carton_id,m.active
             FROM shipping.shipment_line s JOIN shipping.shipment_carton m ON m.id=s.membership_id
             JOIN outbound.outbound_order o ON o.id=s.order_id JOIN outbound.outbound_order_line l ON l.id=s.line_id)
            ""","order_code,line_reference,item_code,base_uom",null,"shipment_id"),
        MEMBERS("shipment-cartons","""
            (SELECT s.*,l.code,'C-'||b.id AS barcode,b.status FROM shipping.shipment_carton s
             JOIN packing.carton b ON b.id=s.carton_id JOIN inventory.inventory_lpn l ON l.id=b.lpn_id)
            ""","code,barcode,status","status","shipment_id"),
        STAGED("staged-cartons","""
            (SELECT b.id,b.tenant_id,b.warehouse_id,b.status,l.code,o.code AS order_code,
              COALESCE((SELECT sum(c.quantity) FROM packing.effective_content c WHERE c.carton_id=b.id),0) AS quantity
             FROM packing.carton b JOIN outbound.outbound_order o ON o.id=b.order_id JOIN inventory.inventory_lpn l ON l.id=b.lpn_id
             WHERE b.status='STAGED' AND o.status='OPEN' AND o.order_type<>'TRANSFER'
               AND EXISTS (SELECT 1 FROM packing.staging_assignment s JOIN packing.staging_confirmation confirmation ON confirmation.assignment_id=s.id
                           WHERE s.carton_id=b.id AND s.status='CONFIRMED' AND confirmation.quantity=s.quantity)
               AND NOT EXISTS (SELECT 1 FROM shipping.shipment_carton s WHERE s.carton_id=b.id AND s.active))
            ""","code,order_code","status",null),
        LOADS("loads","loading.load_progress","code,trailer_code,dock_code,route_code,destination_code","status",null),
        ASSIGNMENTS("load-assignments","""
            (SELECT a.*,l.code AS carton_code,s.code AS shipment_code,h.code AS load_code,h.version AS load_version,h.status AS load_status
             FROM loading.assignment a JOIN packing.carton b ON b.id=a.carton_id JOIN inventory.inventory_lpn l ON l.id=b.lpn_id
             JOIN shipping.shipment s ON s.id=a.shipment_id JOIN loading.load_header h ON h.id=a.load_id)
            ""","carton_code,shipment_code,load_code","status","load_id"),
        SCANS("scan-history","loading.scan","action,trailer,dock,carton,diagnostic_code,correlation_id","diagnostic_code","load_id"),
        TRAILERS("trailers","""
            (SELECT t.*,c.code AS carrier_code FROM yard.trailer t JOIN master.carrier_master c ON c.id=t.carrier_id)
            ""","code,equipment,carrier_code","equipment",null),
        VISITS("visits","""
            (SELECT v.*,t.code AS trailer_code FROM yard.trailer_visit v JOIN yard.trailer t ON t.id=v.trailer_id)
            ""","trailer_code,status","status","trailer_id"),
        VISIT_HISTORY("visit-history","yard.visit_history","action,correlation_id",null,"visit_id"),
        GATES("gates","""
            (SELECT g.*,f.code FROM yard.gate g JOIN facility.location_master f ON f.id=g.location_id)
            ""","code",null,null),
        APPOINTMENTS("appointments","""
            (SELECT a.*,f.code AS dock_code FROM inbound.dock_appointment a JOIN facility.location_master f ON f.id=a.dock_location_id
             WHERE a.direction='OUTBOUND')
            ""","dock_code,trailer_reference,status","status","outbound_visit_id"),
        FACILITY("facility-locations","""
            (SELECT f.*,CAST(:tenant_id AS bigint) AS tenant_id FROM facility.location_master f WHERE f.warehouse_id=:warehouse_id)
            ""","code,name",null,null),
        DOCKS("docks","""
            (SELECT f.id,p.tenant_id,p.warehouse_id,f.code,f.name FROM config.location_profile p
             JOIN facility.location_master f ON f.id=p.location_id WHERE p.kind='DOCK' AND p.status='ACTIVE')
            ""","code,name",null,null),
        CARRIERS("carriers","""
            (SELECT c.id,c.tenant_id,CAST(:warehouse_id AS bigint) AS warehouse_id,c.code,c.name,c.status
             FROM master.carrier_master c WHERE c.status='ACTIVE')
            ""","code,name","status",null),
        VERIFICATIONS("verifications","""
            (SELECT v.*,h.code AS load_code FROM loading.verification v JOIN loading.load_header h ON h.id=v.load_id)
            ""","load_code,correlation_id",null,"load_id"),
        FINDINGS("verification-findings","loading.verification_finding","code,detail","code","verification_id"),
        CLOSURES("closures","""
            (SELECT c.*,s.code AS seal FROM loading.closure c LEFT JOIN yard.trailer_seal s ON s.id=c.seal_id)
            ""","seal,correlation_id",null,"load_id"),
        SEALS("seals","yard.trailer_seal","code,correlation_id",null,"load_id"),
        CONFIRMATIONS("confirmations","shipping.confirmation","id,correlation_id",null,"shipment_id"),
        FAILURE("confirmation-failures","shipping.confirmation_failure","reason,correlation_id",null,"shipment_id"),
        DEPARTURE("departures","""
            (SELECT d.*,h.code AS load_code,t.code AS trailer_code,f.code AS gate_code
             FROM transport.dispatch d JOIN loading.load_header h ON h.id=d.load_id JOIN yard.trailer t ON t.id=d.trailer_id
             JOIN yard.gate g ON g.id=d.gate_id JOIN facility.location_master f ON f.id=g.location_id)
            ""","load_code,trailer_code,gate_code,route_code",null,"load_id"),
        DOCUMENTS("documents","transport.document","document_type,load_id,shipment_id","document_type","load_id"),
        HISTORY("shipment-history","shipping.shipment_history","action,status,notes,correlation_id","action","shipment_id"),
        TRACKING("tracking-history","shipping.tracking_history","event_code,notes,correlation_id","event_code","shipment_id"),
        EXCEPTIONS("exceptions","shipping.exception","code,description,correlation_id","status","load_id"),
        DIAGNOSTIC("diagnostics","shipping.finding","code,entity_type,detail,correlation_id","code","shipment_id"),
        POLICY("policies","shipping.policy","revision",null,null);

        final String path,source,search,status,parent;
        Resource(String path,String source,String search,String status,String parent) {
            this.path=path;this.source=source;this.search=search;this.status=status;this.parent=parent;
        }
        static Resource of(String path) {
            for (var kind:values()) if (kind.path.equals(path)) return kind;
            throw new CatalogNotFound("Shipping resource");
        }
        String permission() { return this==DIAGNOSTIC?DIAGNOSTICS:READ; }
    }

    private final OpsDatabase db;
    ShippingRead(OpsDatabase db) { this.db=db; }

    @GetMapping("/{resource}")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    ResultPage<Map<String,Object>> list(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable String resource,@Valid @ModelAttribute CatalogPagination pagination,@Valid @ModelAttribute Filters filters) {
        var kind=Resource.of(resource);
        var scope=db.scope(tenant,warehouse,kind.permission());
        var page=pagination.toPageRequest();
        var args=v("q",filters.q()==null?"":filters.q().strip(),"size",page.getPageSize(),"offset",page.getOffset());
        String from=" FROM "+kind.source+" r WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id"+
                " AND strpos(lower(concat_ws(' ', "+kind.search+")),lower(:q))>0";
        if (kind.status!=null && filters.status()!=null && !filters.status().isBlank()) {
            from+=" AND "+kind.status+"=:filter";
            args.put("filter",code(filters.status()));
        }
        if (kind.parent!=null && filters.parent()!=null) {
            from+=" AND "+kind.parent+"=:parent";
            args.put("parent",filters.parent());
        }
        long count=db.count("SELECT count(*)"+from,scope,args);
        String ordering=kind==Resource.SHIPMENTS?"priority,starts_at,id":kind==Resource.DIAGNOSTIC?"observed_at DESC,id DESC":"id DESC";
        String selected=kind==Resource.DOCUMENTS?"r.id,r.tenant_id,r.warehouse_id,r.load_id,r.shipment_id,r.document_type,r.revision,r.created_at":"r.*";
        var items=db.rows("SELECT "+selected+from+" ORDER BY "+ordering+" LIMIT :size OFFSET :offset",scope,args);
        return ResultPage.of(items.stream().map(OpsDatabase::present).toList(),page,count);
    }

    @GetMapping("/{resource}/{id}")
    @Transactional(readOnly=true)
    Map<String,Object> detail(@PathVariable @Positive long tenant,@PathVariable @Positive long warehouse,
            @PathVariable String resource,@PathVariable @Positive long id) {
        var kind=Resource.of(resource);
        var scope=db.scope(tenant,warehouse,kind.permission());
        return present(db.find(kind.source+" r",scope,id));
    }
}
