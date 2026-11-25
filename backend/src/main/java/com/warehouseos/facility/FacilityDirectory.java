package com.warehouseos.facility;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.warehouseos.foundation.CatalogItem;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.CatalogPage;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.CatalogWrite;
import com.warehouseos.tenant.TenantDirectory;

@Service
@Profile("local")
@Transactional
public class FacilityDirectory {

    private final TenantDirectory tenants;
    private final WarehouseRepository warehouseRepository;
    private final WarehouseZoneRepository zoneRepository;
    private final LocationRepository locationRepository;

    FacilityDirectory(TenantDirectory tenants, WarehouseRepository warehouseRepository, WarehouseZoneRepository zoneRepository, LocationRepository locationRepository) {
        this.tenants = tenants;
        this.warehouseRepository = warehouseRepository;
        this.zoneRepository = zoneRepository;
        this.locationRepository = locationRepository;
    }

    @Transactional(readOnly = true)
    public CatalogPage listWarehouses(long companyId, CatalogPagination pagination) {
        tenants.requireCompany(companyId);
        return CatalogPage.from(warehouseRepository.findAllByCompanyId(companyId, pagination.toPageRequest()));
    }

    @Transactional(readOnly = true)
    public CatalogItem getWarehouse(long companyId, long id) {
        return CatalogItem.from(warehouse(companyId, id));
    }

    public CatalogItem createWarehouse(long companyId, CatalogWrite input) {
        tenants.requireCompany(companyId);
        return CatalogItem.from(warehouseRepository.save(new Warehouse(companyId, input)));
    }

    public CatalogItem updateWarehouse(long companyId, long id, CatalogWrite input) {
        Warehouse record = warehouse(companyId, id);
        record.update(input);
        return CatalogItem.from(record);
    }

    public void deleteWarehouse(long companyId, long id) {
        warehouseRepository.delete(warehouse(companyId, id));
    }

    private Warehouse warehouse(long companyId, long id) {
        return CatalogNotFound.require(warehouseRepository.findByIdAndCompanyId(id, companyId), "Warehouse");
    }

    @Transactional(readOnly = true)
    public CatalogPage listZones(long warehouseId, CatalogPagination pagination) {
        CatalogNotFound.require(warehouseRepository.findById(warehouseId), "Warehouse");
        return CatalogPage.from(zoneRepository.findAllByWarehouseId(warehouseId, pagination.toPageRequest()));
    }

    @Transactional(readOnly = true)
    public CatalogItem getZone(long warehouseId, long id) {
        return CatalogItem.from(zone(warehouseId, id));
    }

    public CatalogItem createZone(long warehouseId, CatalogWrite input) {
        CatalogNotFound.require(warehouseRepository.findById(warehouseId), "Warehouse");
        return CatalogItem.from(zoneRepository.save(new WarehouseZone(warehouseId, input)));
    }

    public CatalogItem updateZone(long warehouseId, long id, CatalogWrite input) {
        WarehouseZone record = zone(warehouseId, id);
        record.update(input);
        return CatalogItem.from(record);
    }

    public void deleteZone(long warehouseId, long id) {
        zoneRepository.delete(zone(warehouseId, id));
    }

    private WarehouseZone zone(long warehouseId, long id) {
        return CatalogNotFound.require(zoneRepository.findByIdAndWarehouseId(id, warehouseId), "Zone");
    }

    @Transactional(readOnly = true)
    public CatalogPage listLocations(long warehouseId, long zoneId, CatalogPagination pagination) {
        zone(warehouseId, zoneId);
        return CatalogPage.from(locationRepository.findAllByWarehouseIdAndZoneId(warehouseId, zoneId, pagination.toPageRequest()));
    }

    @Transactional(readOnly = true)
    public CatalogItem getLocation(long warehouseId, long zoneId, long id) {
        return CatalogItem.from(location(warehouseId, zoneId, id));
    }

    public CatalogItem createLocation(long warehouseId, long zoneId, CatalogWrite input) {
        zone(warehouseId, zoneId);
        return CatalogItem.from(locationRepository.save(new Location(warehouseId, zoneId, input)));
    }

    public CatalogItem updateLocation(long warehouseId, long zoneId, long id, CatalogWrite input) {
        Location record = location(warehouseId, zoneId, id);
        record.update(input);
        return CatalogItem.from(record);
    }

    public void deleteLocation(long warehouseId, long zoneId, long id) {
        locationRepository.delete(location(warehouseId, zoneId, id));
    }

    private Location location(long warehouseId, long zoneId, long id) {
        return CatalogNotFound.require(locationRepository.findByIdAndWarehouseIdAndZoneId(id, warehouseId, zoneId), "Location");
    }
}
