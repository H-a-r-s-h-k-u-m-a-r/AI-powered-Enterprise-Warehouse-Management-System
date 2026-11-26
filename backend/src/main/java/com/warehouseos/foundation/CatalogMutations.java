package com.warehouseos.foundation;

import java.util.function.Function;

import org.springframework.context.annotation.Profile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import com.warehouseos.audit.AuditLog;
import com.warehouseos.iam.Scope;

@Component
@Profile("local")
public class CatalogMutations {

    private final AuditLog audit;

    CatalogMutations(AuditLog audit) {
        this.audit = audit;
    }

    public <Entity extends CatalogEntity> CatalogItem create(JpaRepository<Entity, Long> repository,
            Entity record, String type, Function<Entity, Scope> scope) {
        Entity saved = repository.saveAndFlush(record);
        CatalogItem result = CatalogItem.from(saved);
        audit.change("CREATE", type, saved.getId(), scope.apply(saved), null, result);
        return result;
    }

    public <Entity extends CatalogEntity> CatalogItem update(JpaRepository<Entity, Long> repository,
            Entity record, String type, Scope scope, String ifMatch, CatalogWrite input) {
        if (ifMatch == null) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED, "Supply the current If-Match value.");
        }
        if (!ifMatch.equals("\"" + record.getVersion() + "\"")) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "This record changed. Reload it before saving.");
        }
        CatalogItem before = CatalogItem.from(record);
        record.update(input);
        repository.flush();
        CatalogItem after = CatalogItem.from(record);
        audit.change("UPDATE", type, record.getId(), scope, before, after);
        return after;
    }

    public <Entity extends CatalogEntity> void delete(JpaRepository<Entity, Long> repository,
            Entity record, String type, Scope scope) {
        CatalogItem before = CatalogItem.from(record);
        repository.delete(record);
        repository.flush();
        audit.change("DELETE", type, record.getId(), scope, before, null);
    }
}
