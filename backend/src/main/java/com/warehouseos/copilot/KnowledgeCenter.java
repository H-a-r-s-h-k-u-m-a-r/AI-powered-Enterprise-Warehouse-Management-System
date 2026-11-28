package com.warehouseos.copilot;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class KnowledgeCenter {
    static final String READ="ai.knowledge.read", MANAGE="ai.knowledge.manage";
    record Publication(@NotBlank @Pattern(regexp="[A-Z0-9_-]{1,50}") String code,
                       @NotBlank @Size(max=160) String title,
                       @NotBlank @Pattern(regexp="WAREHOUSE|ADMINISTRATORS") String visibility,
                       @NotBlank @Size(max=180) String source,
                       @NotBlank @Size(max=45000) String content) {}
    record Hit(long id,String title,String source,String revision,String ordinal,String excerpt) {}
    private final OpsDatabase db;

    KnowledgeCenter(OpsDatabase db) {this.db=db;}

    @Transactional
    public Map<String,Object> publish(long tenant,long warehouse,String expected,Publication input) {
        var scope=db.scope(tenant,warehouse,MANAGE);
        db.lock(scope);
        var before=db.optional("""
                SELECT * FROM knowledge.document WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND code=:code
                """,scope,v("code",input.code()));
        match(expected,before==null?0:number(before,"version"));
        String safe=CopilotRedaction.text(Normalizer.normalize(input.content(),Normalizer.Form.NFKC),45000);
        var parts=chunks(safe);
        if (parts.isEmpty()) throw invalid("Publish readable document text.");
        String title=CopilotRedaction.text(input.title(),160), source=CopilotRedaction.text(input.source(),180);
        if (title.isBlank() || source.isBlank()) throw invalid("Supply a readable title and source label.");
        Map<String,Object> document;
        if (before==null) document=db.insert("knowledge.document",scope,v("code",input.code(),"title",title,
                "visibility",input.visibility(),"created_by",db.actor()));
        else {
            if (!before.get("title").equals(title) || !before.get("visibility").equals(input.visibility())) {
                throw invalid("Publish revisions with the existing title and access class.");
            }
            document=db.revise("knowledge.document",scope,before,v("active",true));
        }
        long version=db.count("SELECT COALESCE(max(revision),0) FROM knowledge.document_version WHERE document_id=:id",
                scope,v("id",document.get("id")))+1;
        var revision=db.insert("knowledge.document_version",scope,v("document_id",document.get("id"),"revision",version,
                "digest",db.fingerprint(safe),"source_reference",source,"author_id",db.actor(),"correlation_id",db.correlation()));
        for (int index=0;index<parts.size();index++) {
            db.insert("knowledge.chunk",scope,v("version_id",revision.get("id"),"ordinal",index+1,"content",parts.get(index)));
        }
        db.audit("PUBLISH","copilot_knowledge",scope,before,document);
        var result=present(document);
        result.put("revision",Long.toString(version));result.put("chunks",parts.size());
        return result;
    }

    @Transactional
    public Map<String,Object> deactivate(long tenant,long warehouse,long id,String expected) {
        var scope=db.scope(tenant,warehouse,MANAGE);
        db.lock(scope);
        var row=db.find("knowledge.document",scope,id);
        match(expected,number(row,"version"));
        var changed=db.revise("knowledge.document",scope,row,v("active",false));
        db.audit("DEACTIVATE","copilot_knowledge",scope,row,changed);
        return present(changed);
    }

    @Transactional(readOnly=true)
    public ResultPage<Map<String,Object>> list(long tenant,long warehouse,CatalogPagination pagination) {
        var scope=db.scope(tenant,warehouse,READ);
        var page=pagination.toPageRequest();
        var filters=v("management",db.can(scope,MANAGE),"size",page.getPageSize(),"offset",page.getOffset());
        String from="""
                 FROM knowledge.document d WHERE d.tenant_id=:tenant_id AND d.warehouse_id=:warehouse_id
                 AND (d.active OR :management) AND (d.visibility='WAREHOUSE' OR :management)
                """;
        var rows=db.rows("""
                SELECT id,code,title,visibility,active,version,created_at,
                    (SELECT max(revision) FROM knowledge.document_version WHERE document_id=d.id) AS revision
                """+from+" ORDER BY id DESC LIMIT :size OFFSET :offset",scope,filters);
        return ResultPage.of(rows.stream().map(OpsDatabase::present).toList(),page,db.count("SELECT count(*)"+from,scope,filters));
    }

    @Transactional(readOnly=true)
    public List<Hit> retrieve(Scope scope,String query) {
        db.scope(scope.tenantId(),scope.warehouseId(),READ);
        return db.rows("""
                SELECT c.id,c.content,d.title,v.source_reference,v.revision,c.ordinal
                  FROM knowledge.chunk c JOIN knowledge.document_version v ON v.id=c.version_id
                  JOIN knowledge.document d ON d.id=v.document_id,
                  websearch_to_tsquery('english',:query) AS terms
                WHERE d.tenant_id=:tenant_id AND d.warehouse_id=:warehouse_id AND d.active
                  AND (d.visibility='WAREHOUSE' OR :management)
                  AND v.revision=(SELECT max(older.revision) FROM knowledge.document_version older WHERE older.document_id=d.id)
                  AND c.search_terms @@ terms
                ORDER BY ts_rank_cd(c.search_terms,terms) DESC,c.id LIMIT 5
                """,scope,v("query",query,"management",db.can(scope,MANAGE))).stream()
                .map(row->new Hit(number(row,"id"),(String)row.get("title"),(String)row.get("source_reference"),
                        row.get("revision").toString(),row.get("ordinal").toString(),
                        CopilotRedaction.text((String)row.get("content"),420))).toList();
    }

    boolean canReadChunk(Scope scope,long id) {
        return db.count("""
                SELECT count(*) FROM knowledge.chunk c JOIN knowledge.document_version v ON v.id=c.version_id
                JOIN knowledge.document d ON d.id=v.document_id
                WHERE c.tenant_id=:tenant_id AND c.warehouse_id=:warehouse_id AND c.id=:id AND d.active
                    AND (d.visibility='WAREHOUSE' OR :management)
                """,scope,v("id",id,"management",db.can(scope,MANAGE)))==1;
    }

    static List<String> chunks(String content) {
        var words=content.replaceAll("\\s+"," ").strip();
        var result=new ArrayList<String>();
        for (int start=0;start<words.length();) {
            int end=Math.min(words.length(),850+start);
            if (end<words.length()) {
                int boundary=words.lastIndexOf(' ',end);
                if (boundary>start+500) end=boundary;
            }
            String chunk=words.substring(start,end).strip();
            if (!chunk.isEmpty()) result.add(chunk);
            start=end;
        }
        return result;
    }
}
