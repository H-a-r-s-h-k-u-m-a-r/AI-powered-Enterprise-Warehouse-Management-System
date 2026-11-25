package com.warehouseos.facility;

import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface LocationRepository extends JpaRepository<Location, Long> {

    Page<Location> findAllByWarehouseIdAndZoneId(long warehouseId, long zoneId, Pageable pageable);

    Optional<Location> findByIdAndWarehouseIdAndZoneId(long id, long warehouseId, long zoneId);
}
