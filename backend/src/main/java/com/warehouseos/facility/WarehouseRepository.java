package com.warehouseos.facility;

import java.util.Collection;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface WarehouseRepository extends JpaRepository<Warehouse, Long> {

    Page<Warehouse> findAllByCompanyId(long companyId, Pageable pageable);

    Page<Warehouse> findAllByCompanyIdAndIdIn(long companyId, Collection<Long> ids, Pageable pageable);

    Optional<Warehouse> findByIdAndCompanyId(long id, long companyId);
}
