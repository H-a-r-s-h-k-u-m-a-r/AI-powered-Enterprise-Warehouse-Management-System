package com.warehouseos.execution;

import java.util.Map;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.warehouseos.iam.Scope;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.execution.ExecutionData.*;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class InternalLabels {
    static final String LABEL = "packing.label_request";
    private static final Map<Character, Integer> CODE39 = Map.ofEntries(
            Map.entry('0',0x034), Map.entry('1',0x121), Map.entry('2',0x061), Map.entry('3',0x160),
            Map.entry('4',0x031), Map.entry('5',0x130), Map.entry('6',0x070), Map.entry('7',0x025),
            Map.entry('8',0x124), Map.entry('9',0x064), Map.entry('C',0x148), Map.entry('P',0x052),
            Map.entry('-',0x085), Map.entry('*',0x094));
    private final ExecutionData data;

    record Target(@Positive Long taskId, @Positive Long cartonId) {}

    InternalLabels(ExecutionData data) {
        this.data = data;
    }

    @Transactional
    public JsonNode generate(long tenant, long warehouse, String key, Target input) {
        if ((input.taskId()==null)==(input.cartonId()==null)) throw invalid("Select either a pick task or a carton.");
        boolean task = input.taskId()!=null;
        var scope = data.lock(tenant, warehouse, task ? PICK : PACK);
        return data.db.replay(scope, "INTERNAL_LABEL", key, input, () -> {
            if (task) {
                var work = data.db.find(TASK, scope, input.taskId());
                if (!"PICK".equals(work.get("task_type"))) throw invalid("Select a picking task for a pick label.");
            } else {
                data.db.find(PackingData.CARTON, scope, input.cartonId());
            }
            String barcode = task ? "P-" + input.taskId() : "C-" + input.cartonId();
            if (data.db.count("SELECT count(*) FROM " + LABEL + " WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND barcode=:barcode",
                    scope, v("barcode", barcode))>0) throw conflict("Use authorized reprint for an existing label.");
            var request = data.add(LABEL, scope, v("task_id", input.taskId(), "carton_id", input.cartonId(), "barcode", barcode));
            data.db.audit("CREATE", "internal_label", scope, null, request);
            return generation(scope, request, "GENERATE", null);
        });
    }

    @Transactional
    public JsonNode reprint(long tenant, long warehouse, long id, String key, PackingExecution.Reason input) {
        var scope = data.lock(tenant, warehouse, REPRINT);
        return data.db.replay(scope, "INTERNAL_REPRINT", key, v("id", id, "reason", input), () ->
                generation(scope, data.db.find(LABEL, scope, id), "REPRINT", input.reason().strip()));
    }

    private Map<String,Object> generation(Scope scope, Map<String,Object> request, String action, String reason) {
        var generation = data.add("packing.label_generation", scope,
                v("request_id", request.get("id"), "action", action, "reason", reason));
        data.db.audit(action, "label_generation", scope, null, generation);
        data.event(scope, "label.generated", "label_generation", generation);
        var result = present(request);
        result.put("generation_id", Long.toString(number(generation, "id")));
        result.put("symbology", "CODE_39");
        result.put("svg", svg((String) request.get("barcode")));
        return result;
    }

    static String svg(String barcode) {
        var bars = new StringBuilder();
        int x = 20;
        for (char value : ("*" + barcode + "*").toCharArray()) {
            int encoding = CODE39.get(value);
            for (int position=0; position<9; position++) {
                int width = (encoding & (1 << (8-position))) == 0 ? 2 : 6;
                if (position%2==0) bars.append("<rect x=\"").append(x).append("\" y=\"7\" width=\"")
                        .append(width).append("\" height=\"54\"/>");
                x += width;
            }
            x += 2;
        }
        int width = x+18;
        return ("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 %d 84\" width=\"%d\" height=\"84\">"
                + "<rect width=\"100%%\" height=\"100%%\" fill=\"white\"/><g fill=\"black\">%s</g>"
                + "<text x=\"%d\" y=\"78\" text-anchor=\"middle\" font-family=\"monospace\" font-size=\"13\">%s</text></svg>")
                .formatted(width,width,bars,width/2,barcode);
    }
}
