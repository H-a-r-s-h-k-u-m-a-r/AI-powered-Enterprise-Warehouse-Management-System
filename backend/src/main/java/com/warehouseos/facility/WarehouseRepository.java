package com.warehouseos.facility;

import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface WarehouseRepository extends JpaRepository<Warehouse, Long> {

    Page<Warehouse> findAllByCompanyId(long companyId, Pageable pageable);

    Optional<Warehouse> findByIdAndCompanyId(long id, long companyId);
}
