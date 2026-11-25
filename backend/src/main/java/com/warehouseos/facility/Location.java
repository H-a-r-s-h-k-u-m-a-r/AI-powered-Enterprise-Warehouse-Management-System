package com.warehouseos.facility;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.warehouseos.foundation.CatalogEntity;
import com.warehouseos.foundation.CatalogWrite;

@Entity
@Table(schema = "facility", name = "location_master")
public class Location extends CatalogEntity {

    @Column(name = "warehouse_id", nullable = false, updatable = false)
    private long warehouseId;

    @Column(name = "zone_id", nullable = false, updatable = false)
    private long zoneId;

    protected Location() {
    }

    Location(long warehouseId, long zoneId, CatalogWrite input) {
        super(input);
        this.warehouseId = warehouseId;
        this.zoneId = zoneId;
    }
}
