package com.warehouseos.operations;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static com.warehouseos.inbound.OpsDatabase.invalid;

final class IntegrationPayload {
    private static final Set<String> REFERENCES=Set.of("code","sku","externalId","externalReference","controlReference",
            "item","source","transactionType","id","status","uom","quantity","lineReference","schemaVersion","version");
    private IntegrationPayload() {}

    static JsonNode parse(ObjectMapper json,String contentType,String raw) {
        if ("application/json".equals(contentType)) {
            var parsed=json.readTree(raw);
            if (!parsed.isObject()) throw invalid("The integration message must be a JSON object.");
            return parsed;
        }
        var records=csv(raw);
        if (records.size()!=2 || records.get(0).size()!=records.get(1).size()) {
            throw invalid("An integration CSV contains a header and one message record.");
        }
        var object=json.createObjectNode();
        for (int index=0;index<records.getFirst().size();index++) {
            String field=records.getFirst().get(index).strip();
            String value=records.getLast().get(index);
            if (!safeField(field) || object.has(field)) throw invalid("Use unique supported CSV field names.");
            if (value.startsWith("{") || value.startsWith("[")) object.set(field,json.readTree(value));
            else object.put(field,value);
        }
        return object;
    }

    static JsonNode transform(ObjectMapper json,JsonNode original,JsonNode aliases) {
        if (!original.isObject() || !aliases.isObject()) throw invalid("Invalid transformation input.");
        var changed=json.createObjectNode();
        for (var field:original.properties()) {
            var mapped=aliases.path(field.getKey()).asString(field.getKey());
            if (!safeField(mapped) || changed.has(mapped)) throw invalid("The transformation produces a duplicate or invalid field.");
            changed.set(mapped,field.getValue());
        }
        return changed;
    }

    static JsonNode masked(ObjectMapper json,JsonNode node) {
        return masked(json,node,"",0);
    }

    private static JsonNode masked(ObjectMapper json,JsonNode node,String key,int depth) {
        if (depth>=14) return json.getNodeFactory().stringNode("[redacted]");
        if (node.isObject()) {
            var result=json.createObjectNode();
            for (var member:node.properties()) if (safeField(member.getKey())) {
                result.set(member.getKey(),masked(json,member.getValue(),member.getKey(),depth+1));
            }
            return result;
        }
        if (node.isArray()) {
            var result=json.createArrayNode();
            for (var item:node) result.add(masked(json,item,key,depth+1));
            return result;
        }
        if (REFERENCES.contains(key) && (node.isNumber() || node.asString("").matches("[A-Za-z0-9._:-]{1,80}"))) return node;
        return json.getNodeFactory().stringNode("[redacted]");
    }

    static boolean safeField(String value) {
        return value!=null && value.matches("[A-Za-z][A-Za-z0-9_]{0,63}")
                && !value.toLowerCase(Locale.ROOT).matches(".*(password|token|secret|credential|authorization|privatekey|apikey|cookie).*");
    }

    private static List<List<String>> csv(String source) {
        var result=new ArrayList<List<String>>();
        var row=new ArrayList<String>();
        var cell=new StringBuilder();
        boolean quoted=false,closed=false;
        for (int i=0;i<source.length();i++) {
            char current=source.charAt(i);
            if (quoted) {
                if (current!='"') cell.append(current);
                else if (i+1<source.length() && source.charAt(i+1)=='"') { cell.append('"');i++; }
                else { quoted=false;closed=true; }
                continue;
            }
            if (current==',' || current=='\n' || current=='\r') {
                row.add(cell.toString());cell.setLength(0);closed=false;
                if (row.size()>80) throw invalid("The integration CSV has too many columns.");
                if (current!=',') {
                    result.add(List.copyOf(row));row.clear();
                    if (current=='\r' && i+1<source.length() && source.charAt(i+1)=='\n') i++;
                    if (result.size()>2) throw invalid("Submit one CSV message per external identifier.");
                }
            } else if (current=='"' && cell.isEmpty() && !closed) quoted=true;
            else if (current=='"' || closed) throw invalid("Invalid CSV quoting.");
            else cell.append(current);
        }
        if (quoted) throw invalid("Unterminated CSV quote.");
        if (!row.isEmpty() || !cell.isEmpty() || closed) {
            row.add(cell.toString());result.add(List.copyOf(row));
        }
        return result;
    }
}
