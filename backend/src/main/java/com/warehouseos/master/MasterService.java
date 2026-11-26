package com.warehouseos.master;

import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.warehouseos.audit.AuditLog;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.iam.Scope;
import com.warehouseos.iam.ScopeDirectory;
import com.warehouseos.iam.SessionAccess;

@Service
@Profile("local")
class MasterService {
    private final MasterRepository records;
    private final MasterValidation validation;
    private final SessionAccess access;
    private final AuditLog audit;
    private final ScopeDirectory scopes;

    MasterService(MasterRepository records, MasterValidation validation, SessionAccess access, AuditLog audit,
            ScopeDirectory scopes) {
        this.records = records;
        this.validation = validation;
        this.access = access;
        this.audit = audit;
        this.scopes = scopes;
    }

    @Transactional(readOnly = true)
    public ResultPage<MasterResponse> list(MasterResource resource, MasterKey key, PageRequest page,
            String query, String status, String sort, boolean descending, Long warehouseContext) {
        authorize(resource, key, false, warehouseContext);
        return records.list(resource, key, page, query, status, sort, descending,
                resource == MasterResource.ITEMS ? warehouseContext : null);
    }

    @Transactional(readOnly = true)
    public MasterResponse get(MasterResource resource, MasterKey key, long id, Long warehouseContext) {
        authorize(resource, key, false, warehouseContext);
        return records.find(resource, key, id, false, resource == MasterResource.ITEMS ? warehouseContext : null)
                .orElseThrow(() -> new CatalogNotFound("Master data record")).response(resource);
    }

    @Transactional
    public MasterResponse create(MasterResource resource, MasterKey key, MasterWrite input) {
        var scope = authorize(resource, key, true, null);
        if (resource.permissionGroup.equals("partner")) records.lockPartnerDirectory(key.tenantId());
        if (resource == MasterResource.ASSIGNMENTS) {
            access.require(resource.permission(true), Scope.tenant(key.tenantId()));
        }
        guardItemWrite(key, input.status());
        var fields = validation.attributes(resource, input);
        validation.check(resource, key, null, input.status(), fields);
        var saved = records.insert(resource, key, input.status(), fields, scope.companyId());
        var result = saved.response(resource);
        audit.change("CREATE", resource.table, saved.id(), scope, null, result);
        return result;
    }

    @Transactional
    public MasterResponse change(MasterResource resource, MasterKey key, long id, String ifMatch, MasterWrite input) {
        var scope = authorize(resource, key, true, null);
        if (resource.permissionGroup.equals("partner")) records.lockPartnerDirectory(key.tenantId());
        guardItemWrite(key, input == null ? "INACTIVE" : input.status());
        var before = load(resource, key, id, true);
        if (ifMatch == null) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED, "Supply the current If-Match value.");
        }
        if (!ifMatch.equals("\"" + before.version() + "\"")) throw stale();
        String status = input == null ? "INACTIVE" : input.status();
        if (input == null && before.status().equals(status)) return before.response(resource);
        var fields = input == null ? before.attributes() : validation.attributes(resource, input);
        validation.check(resource, key, before, status, fields);
        var after = records.update(resource, key, before, status, fields).orElseThrow(MasterService::stale);
        String action = before.status().equals(status) ? "UPDATE" : status.equals("INACTIVE") ? "DEACTIVATE" : "REACTIVATE";
        var result = after.response(resource);
        audit.change(action, resource.table, id, scope, before.response(resource), result);
        return result;
    }

    private Scope authorize(MasterResource resource, MasterKey key, boolean write, Long warehouseContext) {
        var tenantScope = Scope.tenant(key.tenantId());
        if (key.warehouseId() != null) {
            if (warehouseContext != null) throw MasterValidation.invalid("warehouseContext", "Use the warehouse path.");
            var warehouse = warehouseInTenant(key, key.warehouseId(), resource.permission(write));
            if (!access.can(resource.permission(write), tenantScope) && !records.exists(MasterResource.ASSIGNMENTS,
                    key, java.util.Map.of())) {
                throw new CatalogNotFound("Warehouse item assignment");
            }
            if (!write) load(MasterResource.ITEMS, MasterKey.tenant(key.tenantId()), key.itemId(), false);
            return warehouse;
        }
        if (warehouseContext != null) {
            if (resource != MasterResource.ITEMS && resource.scope != MasterResource.Scope.ITEM) {
                throw MasterValidation.invalid("warehouseContext", "Warehouse context applies to item reads.");
            }
            var warehouse = warehouseInTenant(key, warehouseContext, resource.permission(false));
            if (key.itemId() != null) {
                records.find(MasterResource.ITEMS, MasterKey.tenant(key.tenantId()), key.itemId(), false, warehouseContext)
                        .orElseThrow(() -> new CatalogNotFound("Warehouse item"));
            }
            return warehouse;
        }
        access.require(resource.permission(write), tenantScope);
        if (!records.tenantExists(key.tenantId())) throw new CatalogNotFound("Tenant");
        if (key.itemId() != null && !write) load(MasterResource.ITEMS, MasterKey.tenant(key.tenantId()), key.itemId(), false);
        return tenantScope;
    }

    private Scope warehouseInTenant(MasterKey key, long warehouseId, String permission) {
        // Check the requested scope before resolving IDs so another warehouse cannot be enumerated.
        access.require(permission, new Scope(key.tenantId(), null, warehouseId));
        var actual = scopes.warehouse(warehouseId);
        if (!actual.tenantId().equals(key.tenantId())) throw new CatalogNotFound("Warehouse in this tenant");
        return actual;
    }

    private void guardItemWrite(MasterKey key, String status) {
        if (key.itemId() == null) return;
        var item = load(MasterResource.ITEMS, MasterKey.tenant(key.tenantId()), key.itemId(), true);
        if (status.equals("ACTIVE") && item.status().equals("INACTIVE")) {
            throw MasterValidation.conflict("Reactivate the item before enabling a related record.");
        }
    }

    private MasterRecord load(MasterResource resource, MasterKey key, long id, boolean lock) {
        return records.find(resource, key, id, lock).orElseThrow(() -> new CatalogNotFound("Master data record"));
    }

    private static ResponseStatusException stale() {
        return new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                "This record changed. Reload it before saving.");
    }
}
