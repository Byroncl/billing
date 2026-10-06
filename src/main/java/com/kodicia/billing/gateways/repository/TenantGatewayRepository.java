package com.kodicia.billing.gateways.repository;

import com.kodicia.billing.gateways.domain.TenantGateway;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface TenantGatewayRepository
		extends JpaRepository<TenantGateway, Long>, JpaSpecificationExecutor<TenantGateway> {

	Optional<TenantGateway> findByPublicIdAndTenantId(UUID publicId, Long tenantId);

	boolean existsByTenantIdAndGatewayId(Long tenantId, Long gatewayId);
}
