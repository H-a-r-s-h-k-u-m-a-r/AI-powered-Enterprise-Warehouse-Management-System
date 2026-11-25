package com.warehouseos.tenant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.warehouseos.foundation.CatalogEntity;
import com.warehouseos.foundation.CatalogWrite;

@Entity
@Table(schema = "tenant", name = "company_master")
public class Company extends CatalogEntity {

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private long tenantId;

    protected Company() {
    }

    Company(long tenantId, CatalogWrite input) {
        super(input);
        this.tenantId = tenantId;
    }
}
