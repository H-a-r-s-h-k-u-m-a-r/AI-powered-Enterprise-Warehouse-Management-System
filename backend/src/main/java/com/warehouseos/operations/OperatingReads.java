package com.warehouseos.operations;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static com.warehouseos.inbound.OpsDatabase.*;

@Component
@Profile("local")
class OperatingReads {
    record Query(@Size(max=100) String q,@Size(max=40) String status,@Positive Long parent,
                 @Positive Long interfaceId,@Positive Long systemId,@Positive Long executionId,@Positive Long transactionId,
                 UUID correlationId,OffsetDateTime from,OffsetDateTime through,@Size(max=40) String service,@Size(max=40) String type) {}

    record Resource(String source,String permission,String search,Map<String,String> filterColumns) {
        Resource(String source,String permission,String search) { this(source,permission,search,Map.of()); }
    }

    private final OpsDatabase db;
    OperatingReads(OpsDatabase db) { this.db=db; }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public ResultPage<Map<String,Object>> list(Resource resource,long tenant,long warehouse,CatalogPagination pagination,Query query) {
        var scope=db.scope(tenant,warehouse,resource.permission());
        if (query.from()!=null && query.through()!=null && !query.through().isAfter(query.from())) {
            throw invalid("End the time range after it starts.");
        }
        var page=pagination.toPageRequest();
        var fields=v("q",query.q()==null?"":query.q().strip(),"size",page.getPageSize(),"offset",page.getOffset());
        var supported=v("status",query.status(),"parent",query.parent(),"interface",query.interfaceId(),"system",query.systemId(),
                "execution",query.executionId(),"transaction",query.transactionId(),"correlation",query.correlationId(),
                "from",query.from(),"through",query.through(),"service",query.service(),"type",query.type());
        StringBuilder from=new StringBuilder(" FROM ").append(resource.source())
                .append(" r WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id")
                .append(" AND strpos(lower(concat_ws(' ', ").append(resource.search()).append(")),lower(:q))>0");
        resource.filterColumns().forEach((name,column) -> {
            Object value=supported.get(name);
            if (value==null || value instanceof String text && text.isBlank()) return;
            String operator=switch (name) {case "from" -> ">=";case "through" -> "<";default -> "=";};
            from.append(" AND ").append(column).append(operator).append(':').append(name);
            fields.put(name,value);
        });
        long count=db.count("SELECT count(*)"+from,scope,fields);
        var rows=db.rows("SELECT r.*"+from+" ORDER BY id DESC LIMIT :size OFFSET :offset",scope,fields);
        return ResultPage.of(rows.stream().map(OpsDatabase::present).toList(),page,count);
    }

    @Transactional(readOnly=true)
    public Map<String,Object> detail(Resource resource,long tenant,long warehouse,long id) {
        var scope=db.scope(tenant,warehouse,resource.permission());
        return present(db.find(resource.source()+" r",scope,id));
    }

    static Resource select(Map<String,Resource> resources,String name) {
        var resource=resources.get(name);
        if (resource==null) throw new CatalogNotFound("Operational resource");
        return resource;
    }
}
