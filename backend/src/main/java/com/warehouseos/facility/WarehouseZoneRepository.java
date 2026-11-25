package com.warehouseos.facility;

import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface WarehouseZoneRepository extends JpaRepository<WarehouseZone, Long> {

    Page<WarehouseZone> findAllByWarehouseId(long warehouseId, Pageable pageable);

    Optional<WarehouseZone> findByIdAndWarehouseId(long id, long warehouseId);
}
