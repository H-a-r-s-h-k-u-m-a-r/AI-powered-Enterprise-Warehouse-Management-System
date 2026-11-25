package com.warehouseos.tenant;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.warehouseos.foundation.CatalogEntity;
import com.warehouseos.foundation.CatalogWrite;

@Entity
@Table(schema = "tenant", name = "tenant_master")
public class Tenant extends CatalogEntity {

    protected Tenant() {
    }

    Tenant(CatalogWrite input) {
        super(input);
    }
}
