package com.warehouseos.facility;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.warehouseos.foundation.CatalogEntity;
import com.warehouseos.foundation.CatalogWrite;

@Entity
@Table(schema = "facility", name = "warehouse_zone")
public class WarehouseZone extends CatalogEntity {

    @Column(name = "warehouse_id", nullable = false, updatable = false)
    private long warehouseId;

    protected WarehouseZone() {
    }

    WarehouseZone(long warehouseId, CatalogWrite input) {
        super(input);
        this.warehouseId = warehouseId;
    }
}
