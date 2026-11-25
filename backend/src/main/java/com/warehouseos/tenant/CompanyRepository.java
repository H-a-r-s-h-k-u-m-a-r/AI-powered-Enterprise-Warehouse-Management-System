package com.warehouseos.tenant;

import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface CompanyRepository extends JpaRepository<Company, Long> {

    Page<Company> findAllByTenantId(long tenantId, Pageable pageable);

    Optional<Company> findByIdAndTenantId(long id, long tenantId);
}
