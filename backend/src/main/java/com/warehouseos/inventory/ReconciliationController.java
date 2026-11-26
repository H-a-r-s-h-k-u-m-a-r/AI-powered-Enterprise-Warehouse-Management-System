package com.warehouseos.inventory;

import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import static com.warehouseos.inbound.OpsDatabase.invalid;

@RestController
@Profile("local")
@RequestMapping(InventoryController.ROOT)
class ReconciliationController {
    private final InventoryReconciliation reconciliation;

    ReconciliationController(InventoryReconciliation reconciliation) {
        this.reconciliation = reconciliation;
    }

    @PostMapping("/snapshots")
    JsonNode capture(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key",required=false) String key,
            @Valid @RequestBody InventoryReconciliation.Snapshot input) {
        return reconciliation.capture(tenant, warehouse, key, input);
    }

    @PostMapping("/reconciliations")
    JsonNode upload(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key",required=false) String key,
            @Valid @RequestBody InventoryReconciliation.Import input) {
        return reconciliation.importSnapshot(tenant, warehouse, key, input);
    }

    @PostMapping(path="/reconciliations/csv", consumes="text/csv")
    JsonNode csv(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @RequestHeader(value="Idempotency-Key",required=false) String key, @RequestParam @Positive long localSnapshotId,
            @RequestParam String source, @RequestParam OffsetDateTime observedAt, @RequestParam String controlReference,
            HttpServletRequest request) throws IOException {
        return reconciliation.importSnapshot(tenant, warehouse, key, new InventoryReconciliation.Import(
                localSnapshotId, source, observedAt, controlReference, parseCsv(request.getReader())));
    }

    @PostMapping("/reconciliations/{id}/resolve")
    Map<String, Object> resolve(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value="If-Match",required=false) String version,
            @Valid @RequestBody InventoryReconciliation.Review input) {
        return reconciliation.review(tenant, warehouse, id, version, input);
    }

    private static List<InventoryReconciliation.ExternalLine> parseCsv(Reader reader) throws IOException {
        final int maxCharacters = 1_048_576;
        if (!"item,uom,quantity".equals(csvLine(reader, 200, "CSV header").replaceFirst("^\uFEFF", ""))) {
            throw invalid("The CSV header must be item,uom,quantity.");
        }
        int remaining = maxCharacters;
        var lines = new ArrayList<InventoryReconciliation.ExternalLine>();
        while (true) {
            String line = csvLine(reader, Math.min(remaining,500), "CSV row");
            if (line == null) return lines;
            remaining -= line.length() + 2;
            if (remaining < 0 || lines.size() >= 5000) throw invalid("The CSV exceeds its size or row limit.");
            var fields = csvFields(line);
            if (fields.size() != 3 || !fields.get(2).matches("[0-9]{1,18}(\\.[0-9]{1,6})?")) {
                throw invalid("Each CSV row must contain item,uom,quantity in decimal notation.");
            }
            lines.add(new InventoryReconciliation.ExternalLine(fields.get(0), fields.get(1), new BigDecimal(fields.get(2))));
        }
    }

    private static String csvLine(Reader reader, int limit, String context) throws IOException {
        var line = new StringBuilder();
        for (int ch; (ch=reader.read())>=0;) {
            if (ch=='\n') return line.toString().replaceFirst("\\r$", "");
            if (line.length() >= limit) throw invalid(context + " exceeds its size limit.");
            line.append((char)ch);
        }
        if (line.isEmpty() && "CSV header".equals(context)) throw invalid("Supply a CSV header.");
        return line.isEmpty() ? null : line.toString();
    }

    private static List<String> csvFields(String line) {
        var fields = new ArrayList<String>();
        int start = 0;
        while (start <= line.length()) {
            if (start < line.length() && line.charAt(start)=='"') {
                var quoted = new StringBuilder();
                boolean closed = false;
                for (++start; start<line.length(); start++) {
                    char ch = line.charAt(start);
                    if (ch!='"') quoted.append(ch);
                    else if (start+1<line.length() && line.charAt(start+1)=='"') {
                        quoted.append('"');
                        start++;
                    } else {
                        start++;
                        closed = true;
                        break;
                    }
                }
                if (!closed || start<line.length() && line.charAt(start)!=',') throw invalid("Invalid quoted CSV field.");
                fields.add(quoted.toString());
            } else {
                int end = line.indexOf(',', start);
                if (end<0) end=line.length();
                var field = line.substring(start,end);
                if (field.indexOf('"')>=0) throw invalid("Invalid quote in CSV field.");
                fields.add(field.strip());
                start=end;
            }
            start++;
        }
        return fields;
    }
}
