package com.kodicia.billing.configurations.repository;

import com.kodicia.billing.configurations.domain.TenantLimits;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TenantLimitsRepository extends JpaRepository<TenantLimits, Long> {

	Optional<TenantLimits> findByTenantId(Long tenantId);
}
