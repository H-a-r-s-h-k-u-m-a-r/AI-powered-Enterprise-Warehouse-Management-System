package com.warehouseos.facility;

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
import com.warehouseos.iam.ScopeDirectory;
import com.warehouseos.iam.SessionAccess;

import static com.warehouseos.iam.SessionAccess.READ_CATALOG;
import static com.warehouseos.iam.SessionAccess.WRITE_CATALOG;

@Service
@Profile("local")
@Transactional
public class FacilityDirectory {

    private final WarehouseRepository warehouses;
    private final WarehouseZoneRepository zones;
    private final LocationRepository locations;
    private final ScopeDirectory scopes;
    private final SessionAccess access;
    private final CatalogMutations mutations;

    FacilityDirectory(WarehouseRepository warehouses, WarehouseZoneRepository zones, LocationRepository locations,
            ScopeDirectory scopes, SessionAccess access, CatalogMutations mutations) {
        this.warehouses = warehouses;
        this.zones = zones;
        this.locations = locations;
        this.scopes = scopes;
        this.access = access;
        this.mutations = mutations;
    }

    @Transactional(readOnly = true)
    public CatalogPage listWarehouses(long companyId, CatalogPagination pagination) {
        Scope scope = scopes.company(companyId);
        access.requireCatalogRead(scope);
        var page = pagination.toPageRequest();
        if (access.can(READ_CATALOG, scope)) {
            return CatalogPage.from(warehouses.findAllByCompanyId(companyId, page));
        }
        var ids = access.withPermission(READ_CATALOG).stream()
                .filter(grant -> Objects.equals(grant.companyId(), companyId))
                .map(SessionAccess.Grant::warehouseId).distinct().toList();
        return CatalogPage.from(ids.isEmpty() ? Page.empty(page) : warehouses.findAllByCompanyIdAndIdIn(companyId, ids, page));
    }

    @Transactional(readOnly = true)
    public CatalogItem getWarehouse(long companyId, long id) {
        access.requireCatalogRead(warehouseScope(companyId, id));
        return CatalogItem.from(warehouse(companyId, id));
    }

    public CatalogItem createWarehouse(long companyId, CatalogWrite input) {
        Scope scope = scopes.company(companyId);
        access.require(WRITE_CATALOG, scope);
        return mutations.create(warehouses, new Warehouse(companyId, input), "WAREHOUSE",
                saved -> new Scope(scope.tenantId(), companyId, saved.getId()));
    }

    public CatalogItem updateWarehouse(long companyId, long id, String ifMatch, CatalogWrite input) {
        Scope scope = warehouseScope(companyId, id);
        access.require(WRITE_CATALOG, scope);
        return mutations.update(warehouses, warehouse(companyId, id), "WAREHOUSE", scope, ifMatch, input);
    }

    public void deleteWarehouse(long companyId, long id) {
        Scope scope = warehouseScope(companyId, id);
        access.require(WRITE_CATALOG, scope);
        mutations.delete(warehouses, warehouse(companyId, id), "WAREHOUSE", scope);
    }

    @Transactional(readOnly = true)
    public CatalogPage listZones(long warehouseId, CatalogPagination pagination) {
        access.requireCatalogRead(scopes.warehouse(warehouseId));
        return CatalogPage.from(zones.findAllByWarehouseId(warehouseId, pagination.toPageRequest()));
    }

    @Transactional(readOnly = true)
    public CatalogItem getZone(long warehouseId, long id) {
        access.requireCatalogRead(scopes.warehouse(warehouseId));
        return CatalogItem.from(zone(warehouseId, id));
    }

    public CatalogItem createZone(long warehouseId, CatalogWrite input) {
        Scope scope = writableWarehouse(warehouseId);
        return mutations.create(zones, new WarehouseZone(warehouseId, input), "ZONE", saved -> scope);
    }

    public CatalogItem updateZone(long warehouseId, long id, String ifMatch, CatalogWrite input) {
        Scope scope = writableWarehouse(warehouseId);
        return mutations.update(zones, zone(warehouseId, id), "ZONE", scope, ifMatch, input);
    }

    public void deleteZone(long warehouseId, long id) {
        Scope scope = writableWarehouse(warehouseId);
        mutations.delete(zones, zone(warehouseId, id), "ZONE", scope);
    }

    @Transactional(readOnly = true)
    public CatalogPage listLocations(long warehouseId, long zoneId, CatalogPagination pagination) {
        access.requireCatalogRead(scopes.warehouse(warehouseId));
        zone(warehouseId, zoneId);
        return CatalogPage.from(locations.findAllByWarehouseIdAndZoneId(warehouseId, zoneId, pagination.toPageRequest()));
    }

    @Transactional(readOnly = true)
    public CatalogItem getLocation(long warehouseId, long zoneId, long id) {
        access.requireCatalogRead(scopes.warehouse(warehouseId));
        return CatalogItem.from(location(warehouseId, zoneId, id));
    }

    public CatalogItem createLocation(long warehouseId, long zoneId, CatalogWrite input) {
        Scope scope = writableWarehouse(warehouseId);
        zone(warehouseId, zoneId);
        return mutations.create(locations, new Location(warehouseId, zoneId, input), "LOCATION", saved -> scope);
    }

    public CatalogItem updateLocation(long warehouseId, long zoneId, long id, String ifMatch, CatalogWrite input) {
        Scope scope = writableWarehouse(warehouseId);
        return mutations.update(locations, location(warehouseId, zoneId, id), "LOCATION", scope, ifMatch, input);
    }

    public void deleteLocation(long warehouseId, long zoneId, long id) {
        Scope scope = writableWarehouse(warehouseId);
        mutations.delete(locations, location(warehouseId, zoneId, id), "LOCATION", scope);
    }

    private Scope writableWarehouse(long warehouseId) {
        Scope scope = scopes.warehouse(warehouseId);
        access.require(WRITE_CATALOG, scope);
        return scope;
    }

    private Scope warehouseScope(long companyId, long id) {
        Scope scope = scopes.warehouse(id);
        if (!Objects.equals(scope.companyId(), companyId)) {
            throw new CatalogNotFound("Warehouse");
        }
        return scope;
    }

    private Warehouse warehouse(long companyId, long id) {
        return CatalogNotFound.require(warehouses.findByIdAndCompanyId(id, companyId), "Warehouse");
    }

    private WarehouseZone zone(long warehouseId, long id) {
        return CatalogNotFound.require(zones.findByIdAndWarehouseId(id, warehouseId), "Zone");
    }

    private Location location(long warehouseId, long zoneId, long id) {
        return CatalogNotFound.require(locations.findByIdAndWarehouseIdAndZoneId(id, warehouseId, zoneId), "Location");
    }
}
