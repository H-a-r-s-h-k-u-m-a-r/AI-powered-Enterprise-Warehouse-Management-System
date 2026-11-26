package com.warehouseos.outbound;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import static com.warehouseos.inbound.OpsDatabase.invalid;

final class OutboundCsv {
    private static final String COLUMNS = "external_reference,order_type,priority,service_level,customer,store,supplier,"
            + "destination_warehouse_id,destination,route,event_code,requested_ship_date,late_ship_date,delivery_date,"
            + "delivery_instructions,line_reference,item,uom,quantity,lot,min_shelf_life_days";
    private static final List<String> HEADER_FIELDS = List.of("type","priority","serviceLevel","customer","store","supplier",
            "destinationWarehouseId","destination","route","eventCode","requestedShipDate","lateShipDate","deliveryDate","deliveryInstructions");
    private static final List<String> LINE_FIELDS = List.of("lineReference","item","uom","quantity","lot","minShelfLifeDays");

    private OutboundCsv() {}

    static List<JsonNode> read(Reader reader,ObjectMapper json) throws IOException {
        var raw = new StringBuilder();
        char[] buffer = new char[8192];
        for (int n; (n=reader.read(buffer))!=-1;) {
            if (raw.length()+n>2_000_000) throw invalid("The CSV exceeds its 2 MB character limit.");
            raw.append(buffer,0,n);
        }
        String[] lines = raw.toString().split("\\r?\\n",-1);
        if (!COLUMNS.equals(lines[0].replaceFirst("^\uFEFF",""))) throw invalid("CSV columns do not match the outbound import contract.");
        Map<String,ObjectNode> orders = new LinkedHashMap<>();
        for (int row=1; row<lines.length; row++) {
            if (lines[row].isBlank()) continue;
            var fields = columns(lines[row],row+1);
            if (fields.size()!=21) throw invalid("CSV row "+(row+1)+" needs exactly 21 columns.");
            String ref = fields.getFirst();
            var header = json.createObjectNode();
            for (int i=0; i<HEADER_FIELDS.size(); i++) add(header,HEADER_FIELDS.get(i),fields.get(i+1));
            String key = ref.isBlank() ? "ROW:"+row : "REF:"+ref;
            var order = orders.get(key);
            if (order==null) {
                order = json.createObjectNode();
                order.put("externalReference",ref);
                order.set("header",header);
                order.putArray("lines");
                orders.put(key,order);
                if (orders.size()>300) throw invalid("An import accepts up to 300 orders.");
            } else if (!order.path("header").equals(header)) {
                order.put("_csvError","CSV row "+(row+1)+" has conflicting repeated order header values.");
            }
            var item = order.withArray("lines").addObject();
            for (int i=0; i<LINE_FIELDS.size(); i++) add(item,LINE_FIELDS.get(i),fields.get(i+15));
        }
        return new ArrayList<>(orders.values());
    }

    private static void add(ObjectNode node,String key,String value) {
        if (!value.isBlank()) node.put(key,value);
    }

    private static List<String> columns(String line,int row) {
        var result = new ArrayList<String>();
        int start=0;
        while (start<=line.length()) {
            if (start<line.length() && line.charAt(start)=='"') {
                var quoted = new StringBuilder();
                boolean closed = false;
                for (++start; start<line.length(); start++) {
                    char ch = line.charAt(start);
                    if (ch!='"') quoted.append(ch);
                    else if (start+1<line.length() && line.charAt(start+1)=='"') {
                        quoted.append('"');
                        start++;
                    } else {
                        closed=true;
                        start++;
                        break;
                    }
                }
                if (!closed || start<line.length() && line.charAt(start)!=',') throw invalid("Invalid CSV quote at row "+row+".");
                result.add(quoted.toString().strip());
            } else {
                int end=line.indexOf(',',start);
                if (end<0) end=line.length();
                var field=line.substring(start,end);
                if (field.indexOf('"')>=0) throw invalid("Invalid CSV quote at row "+row+".");
                result.add(field.strip());
                start=end;
            }
            start++;
        }
        return result;
    }
}
