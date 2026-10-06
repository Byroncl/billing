package com.kodicia.billing.configurations.repository;

import com.kodicia.billing.configurations.domain.TenantSettings;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TenantSettingsRepository extends JpaRepository<TenantSettings, Long> {

	Optional<TenantSettings> findByTenantId(Long tenantId);
}
