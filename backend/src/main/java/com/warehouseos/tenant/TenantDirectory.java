package com.warehouseos.tenant;

import java.util.Objects;

import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.warehouseos.foundation.CatalogItem;
import com.warehouseos.foundation.CatalogMutations;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.CatalogPage;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.CatalogWrite;
import com.warehouseos.iam.Scope;
import com.warehouseos.iam.SessionAccess;

import static com.warehouseos.iam.SessionAccess.READ_CATALOG;
import static com.warehouseos.iam.SessionAccess.WRITE_CATALOG;

@Service
@Profile("local")
@Transactional
public class TenantDirectory {

    private final TenantRepository tenants;
    private final CompanyRepository companies;
    private final SessionAccess access;
    private final CatalogMutations mutations;

    TenantDirectory(TenantRepository tenants, CompanyRepository companies, SessionAccess access,
            CatalogMutations mutations) {
        this.tenants = tenants;
        this.companies = companies;
        this.access = access;
        this.mutations = mutations;
    }

    @Transactional(readOnly = true)
    public CatalogPage listTenants(CatalogPagination pagination) {
        var matching = access.withPermission(READ_CATALOG);
        var page = pagination.toPageRequest();
        if (access.can(READ_CATALOG, Scope.global())) {
            return CatalogPage.from(tenants.findAll(page));
        }
        var ids = matching.stream().map(SessionAccess.Grant::tenantId).distinct().toList();
        return CatalogPage.from(tenants.findAllByIdIn(ids, page));
    }

    @Transactional(readOnly = true)
    public CatalogItem getTenant(long id) {
        access.requireCatalogRead(Scope.tenant(id));
        return CatalogItem.from(tenant(id));
    }

    public CatalogItem createTenant(CatalogWrite input) {
        access.require(WRITE_CATALOG, Scope.global());
        return mutations.create(tenants, new Tenant(input), "TENANT", saved -> Scope.tenant(saved.getId()));
    }

    public CatalogItem updateTenant(long id, String ifMatch, CatalogWrite input) {
        Scope scope = Scope.tenant(id);
        access.require(WRITE_CATALOG, scope);
        return mutations.update(tenants, tenant(id), "TENANT", scope, ifMatch, input);
    }

    public void deleteTenant(long id) {
        access.require(WRITE_CATALOG, Scope.global());
        mutations.delete(tenants, tenant(id), "TENANT", Scope.tenant(id));
    }

    @Transactional(readOnly = true)
    public CatalogPage listCompanies(long tenantId, CatalogPagination pagination) {
        Scope scope = Scope.tenant(tenantId);
        access.requireCatalogRead(scope);
        tenant(tenantId);
        var page = pagination.toPageRequest();
        if (access.can(READ_CATALOG, scope)) {
            return CatalogPage.from(companies.findAllByTenantId(tenantId, page));
        }
        var ids = access.withPermission(READ_CATALOG).stream()
                .filter(grant -> Objects.equals(grant.tenantId(), tenantId))
                .map(SessionAccess.Grant::companyId).filter(Objects::nonNull).distinct().toList();
        return CatalogPage.from(ids.isEmpty() ? Page.empty(page)
                : companies.findAllByTenantIdAndIdIn(tenantId, ids, page));
    }

    @Transactional(readOnly = true)
    public CatalogItem getCompany(long tenantId, long id) {
        access.requireCatalogRead(companyScope(tenantId, id));
        return CatalogItem.from(company(tenantId, id));
    }

    public CatalogItem createCompany(long tenantId, CatalogWrite input) {
        Scope scope = Scope.tenant(tenantId);
        access.require(WRITE_CATALOG, scope);
        tenant(tenantId);
        return mutations.create(companies, new Company(tenantId, input), "COMPANY", saved -> scope);
    }

    public CatalogItem updateCompany(long tenantId, long id, String ifMatch, CatalogWrite input) {
        Scope scope = companyScope(tenantId, id);
        access.require(WRITE_CATALOG, scope);
        return mutations.update(companies, company(tenantId, id), "COMPANY", scope, ifMatch, input);
    }

    public void deleteCompany(long tenantId, long id) {
        Scope scope = companyScope(tenantId, id);
        access.require(WRITE_CATALOG, scope);
        mutations.delete(companies, company(tenantId, id), "COMPANY", scope);
    }

    private Tenant tenant(long id) {
        return CatalogNotFound.require(tenants.findById(id), "Tenant");
    }

    private Company company(long tenantId, long id) {
        return CatalogNotFound.require(companies.findByIdAndTenantId(id, tenantId), "Company");
    }

    private Scope companyScope(long tenantId, long companyId) {
        return new Scope(tenantId, companyId, null);
    }
}
