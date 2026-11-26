package com.warehouseos.outbound;

import java.util.List;
import java.util.Map;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.warehouseos.inbound.OpsDatabase;
import com.warehouseos.iam.Scope;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.outbound.OutboundData.*;

@Service
@Profile("local")
class OutboundImport {
    static final String BATCH = "outbound.order_import_batch";
    static final String RECORD = "outbound.order_import_record";
    private final OpsDatabase db;
    private final OutboundData data;
    private final OutboundOrders orders;
    private final ObjectMapper json;

    OutboundImport(OpsDatabase db,OutboundData data,OutboundOrders orders,ObjectMapper json) {
        this.db = db;
        this.data = data;
        this.orders = orders;
        this.json = json;
    }

    @Transactional
    public long start(long tenant,long warehouse,String source,String control,String format,String key,List<JsonNode> records) {
        var scope = data.lock(tenant,warehouse,IMPORT);
        if (text(control)==null || control.length()>120) throw invalid("Supply a control reference up to 120 characters.");
        if (records.isEmpty() || records.size()>300) throw invalid("An import accepts 1 to 300 orders.");
        if (json.writeValueAsString(records).length()>2_000_000) throw invalid("The import exceeds its 2 MB character limit.");
        var replay = db.replay(scope,"OUTBOUND_IMPORT",key,v("source",source,"control",control,"format",format,"records",records),() -> {
            var batch = db.insert(BATCH,scope,v("source_system",source,"control_reference",control.strip(),"format",format,
                    "row_count",records.size(),"actor_id",db.actor(),"correlation_id",db.correlation()));
            long batchId = number(batch,"id");
            int row = 0;
            for (var record : records) {
                var payload = record==null ? json.getNodeFactory().nullNode() : record;
                var reference = payload.path("externalReference").asString("");
                db.execute("""
                        INSERT INTO outbound.order_import_record (tenant_id,warehouse_id,batch_id,row_number,
                            external_reference,payload,status,actor_id,correlation_id)
                        VALUES (:tenant_id,:warehouse_id,:batch,:row,:reference,CAST(:payload AS jsonb),'PENDING',:actor,:correlation)
                        """,scope,v("batch",batchId,"row",++row,"reference",reference.length()>120 ? null : text(reference),
                        "payload",json.writeValueAsString(payload),"actor",db.actor(),"correlation",db.correlation()));
            }
            data.change(scope,"STAGE","outbound_import_batch",null,batch);
            return v("id",batchId);
        });
        return Long.parseLong(replay.path("id").asString());
    }

    @Transactional(readOnly=true)
    public List<Long> pending(long tenant,long warehouse,long id) {
        var scope = db.scope(tenant,warehouse,IMPORT);
        db.find(BATCH,scope,id);
        return db.rows("""
                SELECT id FROM outbound.order_import_record WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id
                  AND batch_id=:id AND status='PENDING' ORDER BY row_number
                """,scope,v("id",id)).stream().map(row -> number(row,"id")).toList();
    }

    @Transactional
    public Map<String,Object> process(long tenant,long warehouse,long id,String version) {
        var scope = data.lock(tenant,warehouse,IMPORT);
        var row = db.find(RECORD,scope,id);
        if (version!=null) {
            match(version,number(row,"version"));
            if (!"FAILED".equals(row.get("status"))) throw conflict("Only failed records can be retried.");
        } else if (!"PENDING".equals(row.get("status"))) return present(record(row));
        var batch = db.find(BATCH,scope,number(row,"batch_id"));

        OutboundOrders.Intake intake;
        try {
            var payload = json.readTree(row.get("payload").toString());
            if (payload.has("_csvError")) throw invalid(payload.path("_csvError").asString());
            var input = json.treeToValue(payload,OutboundOrderInput.class);
            if (input==null) throw invalid("Supply one order object with header and lines.");
            intake = orders.intake(scope,(String)batch.get("source_system"),input);
        } catch (ResponseStatusException rejected) {
            String message = rejected.getReason();
            return fail(scope,row,rejected.getStatusCode().value()==409
                    ? message.startsWith("External order reference") ? "CONFLICTING_EXTERNAL_ORDER" : "ORDER_CODE_CONFLICT"
                    : "ORDER_VALIDATION_FAILED",message);
        } catch (JacksonException malformed) {
            return fail(scope,row,"INVALID_ORDER_FORMAT","Supply valid order fields, ISO dates, and decimal quantities.");
        }
        var next = db.revise(RECORD,scope,row,v("order_id",intake.order().get("id"),"status",intake.duplicate()?"DUPLICATE":"IMPORTED",
                "attempt",number(row,"attempt")+1));
        data.change(scope,"PROCESS","outbound_import_record",record(row),record(next));
        return present(record(next));
    }

    private Map<String,Object> fail(Scope scope,Map<String,Object> row,String code,String message) {
        long attempt = number(row,"attempt")+1;
        var next = db.revise(RECORD,scope,row,v("status","FAILED","attempt",attempt));
        var error = db.insert("outbound.order_import_error",scope,v("record_id",row.get("id"),"batch_id",row.get("batch_id"),
                "attempt",attempt,"diagnostic_code",code,"detail",message.length()>500 ? message.substring(0,500) : message,
                "actor_id",db.actor(),"correlation_id",db.correlation()));
        data.change(scope,"REJECT","outbound_import_record",record(row),record(next));
        data.change(scope,"REJECT","outbound_import_error",null,error);
        return present(record(next));
    }

    static Map<String,Object> record(Map<String,Object> row) {
        var safe = new java.util.LinkedHashMap<>(row);
        safe.remove("payload");
        return safe;
    }

    @Transactional(readOnly=true)
    public Map<String,Object> summary(long tenant,long warehouse,long batchId) {
        var scope = db.scope(tenant,warehouse,IMPORT);
        return present(db.one(OutboundRead.BATCH_QUERY + " WHERE b.tenant_id=:tenant_id AND b.warehouse_id=:warehouse_id AND b.id=:id GROUP BY b.id",
                scope,v("id",batchId),"Import batch"));
    }
}
