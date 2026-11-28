package com.warehouseos.copilot;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static com.warehouseos.inbound.OpsDatabase.invalid;

final class WorkbenchPlan {
    private WorkbenchPlan() {}
    record Filter(String column,String operation,String parameter) {}
    record Order(String column,boolean descending) {}
    record Plan(String relation,List<String> columns,boolean count,List<Filter> filters,List<Order> order,int limit) {}
    record Bound(String relation,String sql,String display,List<String> columns,List<Object> values,Map<String,String> parameterTypes,int limit) {}
    private static final Map<String,String> OPERATORS=Map.of("EQ","=","NEQ","<>","GT",">","GTE",">=","LT","<","LTE","<=");

    static Bound compile(JsonNode input,ObjectMapper mapper,WorkbenchCatalog.Snapshot catalog,Map<String,String> parameters) {
        final Plan ast;
        try {ast=mapper.treeToValue(input,Plan.class);}
        catch (tools.jackson.core.JacksonException invalid) {throw invalid("The parser returned an invalid query plan.");}
        if (ast==null || ast.columns()==null || ast.filters()==null || ast.order()==null || ast.limit()<1 || ast.limit()>50
                || ast.columns().size()>12 || ast.filters().size()>4 || ast.order().size()>2
                || ast.count()!=ast.columns().isEmpty() || ast.count() && !ast.order().isEmpty()) {
            throw invalid("The parser returned an invalid query plan.");
        }
        var relation=catalog.require(name(ast.relation()));
        var fields=new LinkedHashMap<String,String>();
        relation.columns().forEach(col->fields.put(name(col.name()),col.type()));
        var columns=ast.count()?List.of("count"):ast.columns().stream().map(key->allowed(fields,key)).toList();
        if (Set.copyOf(columns).size()!=columns.size()) throw invalid("Select each column once.");
        var query=new StringBuilder("SELECT ").append(ast.count()?"count(*) AS \"count\"":String.join(", ",columns.stream().map(WorkbenchPlan::quote).toList()))
                .append(" FROM \"diagnostics\".").append(quote(relation.name()));
        var display=new StringBuilder("SELECT ").append(ast.count()?"count(*)":String.join(", ",columns))
                .append(" FROM diagnostics.").append(relation.name());
        var values=new ArrayList<Object>();
        var types=new LinkedHashMap<String,String>();
        for (var filter:ast.filters()) {
            if (filter==null) throw invalid("The parser returned an invalid filter.");
            String field=allowed(fields,filter.column()), parameter=name(filter.parameter()), type=fields.get(field);
            String op=filter.operation()==null?null:OPERATORS.get(filter.operation());
            if (op==null || !parameters.containsKey(parameter)) throw invalid("Provide each required named parameter.");
            var earlier=types.putIfAbsent(parameter,type);
            if (earlier!=null && !earlier.equals(type)) throw invalid("Use separate parameters for different column types.");
            String prefix=(values.isEmpty()?" WHERE ":" AND ")+quote(field)+" "+op+" ";
            query.append(prefix).append('?');
            display.append(values.isEmpty()?" WHERE ":" AND ").append(field).append(' ').append(op).append(" :").append(parameter);
            values.add(bind(parameters.get(parameter),type));
        }
        if (!types.keySet().equals(parameters.keySet())) throw invalid("Remove parameters that the query does not use.");
        if (ast.order().stream().anyMatch(java.util.Objects::isNull)) throw invalid("The parser returned invalid ordering.");
        var ordering=ast.order().stream().map(item->quote(allowed(fields,item.column()))+(item.descending()?" DESC":" ASC")).toList();
        if (!ordering.isEmpty()) {
            String suffix=" ORDER BY "+String.join(", ",ordering);
            query.append(suffix);display.append(suffix.replace("\"",""));
        }
        query.append(" LIMIT ").append(ast.limit());
        display.append(" LIMIT ").append(ast.limit());
        return new Bound(relation.name(),query.toString(),display.toString(),columns,List.copyOf(values),types,ast.limit());
    }

    private static String name(String value) {
        if (value==null || !value.matches("[a-z][a-z0-9_]{0,62}")) throw invalid("Use unquoted lower-case identifiers.");
        return value;
    }

    private static String allowed(Map<String,String> columns,String value) {
        if (!columns.containsKey(name(value))) throw invalid("The selected column is outside the approved catalog.");
        return value;
    }

    // Every identifier reaches this method through the catalog and the bounded identifier grammar.
    private static String quote(String key) {return "\""+name(key)+"\"";}

    private static Object bind(String value,String type) {
        if (value==null || value.length()>120 || value.chars().anyMatch(Character::isISOControl)) {
            throw invalid("Supply a bounded parameter value.");
        }
        try {
            return switch (type.toLowerCase(Locale.ROOT)) {
                case "bigint" -> Long.valueOf(value);
                case "integer","smallint" -> Integer.valueOf(value);
                case "uuid" -> UUID.fromString(value);
                case "date" -> LocalDate.parse(value);
                case "timestamp with time zone" -> OffsetDateTime.parse(value);
                case "boolean" -> {
                    if (!Set.of("true","false").contains(value)) throw invalid("Supply true or false.");
                    yield Boolean.valueOf(value);
                }
                default -> {
                    if (type.startsWith("numeric")) {
                        if (!value.matches("-?[0-9]{1,24}(\\.[0-9]{1,8})?")) throw invalid("Supply a bounded decimal.");
                        yield new BigDecimal(value);
                    }
                    if (!type.equals("text") && !type.startsWith("character varying")) throw invalid("This column type is unsupported for filtering.");
                    yield value;
                }
            };
        } catch (IllegalArgumentException | java.time.DateTimeException invalid) {
            throw invalid("A parameter does not match its approved column type.");
        }
    }
}
