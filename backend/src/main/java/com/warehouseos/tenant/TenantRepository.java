package com.warehouseos.tenant;

import java.util.Collection;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface TenantRepository extends JpaRepository<Tenant, Long> {
    Page<Tenant> findAllByIdIn(Collection<Long> ids, Pageable pageable);
}
