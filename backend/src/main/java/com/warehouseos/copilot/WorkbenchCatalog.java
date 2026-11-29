package com.warehouseos.copilot;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import static com.warehouseos.inbound.OpsDatabase.*;

@Component
@Profile("local")
class WorkbenchCatalog {
    static final String READ="ai.sql.read", GENERATE="ai.sql.generate", EXECUTE="ai.sql.execute", EXPORT="ai.sql.export";
    record Column(String name,String type,boolean nullable,String description) {}
    record Relation(String name,String source,String description,String definitionRevision,List<Column> columns,List<Map<String,Object>> constraints,
                    List<Map<String,Object>> indexes) {}
    record Snapshot(String revision,List<Relation> relations,List<Map<String,Object>> relationships,
                    List<Map<String,Object>> glossary,List<Map<String,Object>> statuses) {
        Relation require(String name) {
            return relations.stream().filter(row->row.name().equals(name)).findFirst()
                    .orElseThrow(()->invalid("Select an approved diagnostic relation in this warehouse."));
        }
    }
    record Template(String code,String relation,String purpose,String sql,Map<String,String> parameters,String filterColumn) {}

    private final OpsDatabase db;
    WorkbenchCatalog(OpsDatabase db) {this.db=db;}

    boolean visible(Scope scope,String name) {
        if (name==null) return false;
        var row=db.optional("SELECT permission FROM workbench.approved_relation WHERE name=:name",scope,v("name",name));
        return row!=null && db.can(scope,(String)row.get("permission"));
    }

    Snapshot list(Scope scope) {
        var approved=db.rows("""
                SELECT p.name,p.source_relation,p.permission,p.description,base.oid AS source_oid,
                    pg_catalog.md5(pg_catalog.pg_get_viewdef(c.oid)) AS definition_revision,
                    a.attname,a.attnotnull,pg_catalog.format_type(a.atttypid,a.atttypmod) AS datatype,
                    pg_catalog.col_description(c.oid,a.attnum) AS column_comment
                FROM workbench.approved_relation p
                JOIN pg_catalog.pg_namespace n ON n.nspname='diagnostics'
                JOIN pg_catalog.pg_class c ON c.relnamespace=n.oid AND c.relname=p.name AND c.relkind='v'
                JOIN pg_catalog.pg_attribute a ON a.attrelid=c.oid AND a.attnum>0 AND NOT a.attisdropped
                JOIN pg_catalog.pg_namespace source ON source.nspname=split_part(p.source_relation,'.',1)
                JOIN pg_catalog.pg_class base ON base.relnamespace=source.oid
                    AND base.relname=split_part(p.source_relation,'.',2)
                ORDER BY p.name,a.attnum
                """,scope,Map.of());
        var groups=new LinkedHashMap<String,List<Map<String,Object>>>();
        approved.stream().filter(row->db.can(scope,(String)row.get("permission"))).forEach(row->
                groups.computeIfAbsent((String)row.get("name"),key->new java.util.ArrayList<>()).add(row));
        var relations=groups.entrySet().stream().map(entry->relation(scope,entry.getKey(),entry.getValue())).toList();
        var relationships=db.rows("SELECT * FROM workbench.relationship ORDER BY left_relation,right_relation",scope,Map.of()).stream()
                .filter(edge->groups.containsKey(edge.get("left_relation")) && groups.containsKey(edge.get("right_relation"))).toList();
        var glossary=db.rows("SELECT * FROM workbench.business_term ORDER BY term",scope,Map.of());
        var statuses=db.rows("SELECT * FROM workbench.status_definition ORDER BY relation_name,status",scope,Map.of()).stream()
                .filter(status->groups.containsKey(status.get("relation_name"))).toList();
        return new Snapshot(db.fingerprint(List.of(relations,relationships,glossary,statuses)),relations,relationships,glossary,statuses);
    }

    Snapshot search(Scope scope,Snapshot full,String query) {
        if (query.isBlank()) return full;
        var matching=db.rows("""
                SELECT name FROM workbench.approved_relation
                WHERE to_tsvector('english', replace(name,'_',' ')||' '||description) @@ websearch_to_tsquery('english',:q)
                  OR strpos(lower(name),lower(:q))>0 ORDER BY name
                """,scope,v("q",query.strip())).stream().map(row->row.get("name")).toList();
        var relations=full.relations().stream().filter(item->matching.contains(item.name())).toList();
        var edges=full.relationships().stream().filter(edge->matching.contains(edge.get("left_relation"))
                || matching.contains(edge.get("right_relation"))).toList();
        var statuses=full.statuses().stream().filter(status->matching.contains(status.get("relation_name"))).toList();
        return new Snapshot(full.revision(),relations,edges,full.glossary(),statuses);
    }

    private Relation relation(Scope scope,String name,List<Map<String,Object>> rows) {
        var first=rows.getFirst();
        var columns=rows.stream().map(row->new Column((String)row.get("attname"),(String)row.get("datatype"),
                !Boolean.TRUE.equals(row.get("attnotnull")),description(row))).toList();
        var source=v("oid",first.get("source_oid"));
        var constraints=db.rows("""
                SELECT conname AS name,CAST(contype AS text) AS kind,
                    CASE WHEN contype='c' THEN pg_catalog.pg_get_constraintdef(oid,true) END AS check_rule,
                    ARRAY(SELECT a.attname FROM unnest(conkey) WITH ORDINALITY AS k(attnum,ord)
                          JOIN pg_catalog.pg_attribute a ON a.attrelid=conrelid AND a.attnum=k.attnum
                          ORDER BY k.ord)::text AS columns
                FROM pg_catalog.pg_constraint WHERE conrelid=CAST(:oid AS oid)
                AND contype IN ('p','f','u','c') ORDER BY conname
                """,scope,source);
        var indexes=db.rows("""
                SELECT c.relname AS name,i.indisvalid AS valid,i.indisready AS ready
                FROM pg_catalog.pg_index i JOIN pg_catalog.pg_class c ON c.oid=i.indexrelid
                WHERE i.indrelid=CAST(:oid AS oid) ORDER BY c.relname
                """,scope,source);
        return new Relation(name,(String)first.get("source_relation"),(String)first.get("description"),
                (String)first.get("definition_revision"),columns,constraints,indexes);
    }

    List<Template> templates(Scope scope,Snapshot snapshot) {
        var allowed=snapshot.relations().stream().map(Relation::name).collect(java.util.stream.Collectors.toSet());
        return db.rows("SELECT * FROM workbench.diagnostic_template ORDER BY code",scope,Map.of()).stream()
                .filter(row->allowed.contains(row.get("relation_name"))).map(row->{
                    var relation=snapshot.require((String)row.get("relation_name"));
                    var field=row.get("filter_column");
                    var fields=String.join(", ",relation.columns().stream().limit(12).map(Column::name).toList());
                    var sql="SELECT "+fields+" FROM diagnostics."+relation.name()
                            +(field==null?"":" WHERE "+field+" = :value")+" LIMIT 25";
                    var parameters=field==null?Map.<String,String>of():Map.of("value",(String)row.get("filter_value"));
                    return new Template((String)row.get("code"),relation.name(),(String)row.get("purpose"),sql,parameters,(String)field);
                }).toList();
    }

    private String description(Map<String,Object> data) {
        if (data.get("column_comment") instanceof String comment) return comment;
        return switch ((String)data.get("attname")) {
            case "quantity" -> "Physical on-hand quantity in the item's base unit";
            case "allocatable_quantity" -> "Quantity currently eligible for new allocations";
            case "reserved_quantity" -> "Units committed to active demand";
            case "held_quantity" -> "Units withheld from available inventory";
            case "allocated_quantity" -> "Units allocated to released wave demand";
            case "picked_quantity" -> "Net confirmed picked units";
            case "packed_quantity" -> "Net confirmed packed units";
            case "staged_quantity" -> "Units staged for loading";
            case "loaded_quantity" -> "Units confirmed on the load";
            case "shipped_quantity" -> "Units backed by a posted shipment confirmation";
            case "observed_at" -> "Observation time supplied by the registered diagnostic";
            case "correlation_id" -> "Identifier linking related warehouse evidence";
            case "id","reference_id","entity_id" -> "Identifier of the observed record";
            case "status" -> "Lifecycle state recorded by the source domain";
            default -> ((String)data.get("attname")).replace('_',' ');
        };
    }
}
