package com.warehouseos.facility;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.warehouseos.foundation.CatalogEntity;
import com.warehouseos.foundation.CatalogWrite;

@Entity
@Table(schema = "facility", name = "warehouse_master")
public class Warehouse extends CatalogEntity {

    @Column(name = "company_id", nullable = false, updatable = false)
    private long companyId;

    protected Warehouse() {
    }

    Warehouse(long companyId, CatalogWrite input) {
        super(input);
        this.companyId = companyId;
    }
}
