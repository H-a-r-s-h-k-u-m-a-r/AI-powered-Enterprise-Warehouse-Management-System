package com.warehouseos.tenant;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.warehouseos.foundation.CatalogItem;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.CatalogPage;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.CatalogWrite;

@Service
@Profile("local")
@Transactional
public class TenantDirectory {

    private final TenantRepository tenantRepository;
    private final CompanyRepository companyRepository;

    TenantDirectory(TenantRepository tenantRepository, CompanyRepository companyRepository) {
        this.tenantRepository = tenantRepository;
        this.companyRepository = companyRepository;
    }

    @Transactional(readOnly = true)
    public CatalogPage listTenants(CatalogPagination pagination) {
        return CatalogPage.from(tenantRepository.findAll(pagination.toPageRequest()));
    }

    @Transactional(readOnly = true)
    public CatalogItem getTenant(long id) {
        return CatalogItem.from(tenant(id));
    }

    public CatalogItem createTenant(CatalogWrite input) {
        return CatalogItem.from(tenantRepository.save(new Tenant(input)));
    }

    public CatalogItem updateTenant(long id, CatalogWrite input) {
        Tenant record = tenant(id);
        record.update(input);
        return CatalogItem.from(record);
    }

    public void deleteTenant(long id) {
        tenantRepository.delete(tenant(id));
    }

    private Tenant tenant(long id) {
        return CatalogNotFound.require(tenantRepository.findById(id), "Tenant");
    }

    @Transactional(readOnly = true)
    public CatalogPage listCompanies(long tenantId, CatalogPagination pagination) {
        tenant(tenantId);
        return CatalogPage.from(companyRepository.findAllByTenantId(tenantId, pagination.toPageRequest()));
    }

    @Transactional(readOnly = true)
    public CatalogItem getCompany(long tenantId, long id) {
        return CatalogItem.from(company(tenantId, id));
    }

    public CatalogItem createCompany(long tenantId, CatalogWrite input) {
        tenant(tenantId);
        return CatalogItem.from(companyRepository.save(new Company(tenantId, input)));
    }

    public CatalogItem updateCompany(long tenantId, long id, CatalogWrite input) {
        Company record = company(tenantId, id);
        record.update(input);
        return CatalogItem.from(record);
    }

    public void deleteCompany(long tenantId, long id) {
        companyRepository.delete(company(tenantId, id));
    }

    private Company company(long tenantId, long id) {
        return CatalogNotFound.require(companyRepository.findByIdAndTenantId(id, tenantId), "Company");
    }

    @Transactional(readOnly = true)
    public void requireCompany(long companyId) {
        CatalogNotFound.require(companyRepository.findById(companyId), "Company");
    }
}
