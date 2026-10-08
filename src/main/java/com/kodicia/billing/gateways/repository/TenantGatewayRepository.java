package com.kodicia.billing.gateways.repository;

import com.kodicia.billing.gateways.domain.TenantGateway;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TenantGatewayRepository
		extends JpaRepository<TenantGateway, Long>, JpaSpecificationExecutor<TenantGateway> {

	Optional<TenantGateway> findByPublicIdAndTenantId(UUID publicId, Long tenantId);

	boolean existsByTenantIdAndGatewayId(Long tenantId, Long gatewayId);

	Optional<TenantGateway> findByNotificationKey(String notificationKey);

	/** The tenant's gateways that are enabled for it and active in the catalog, by gateway code (one query). */
	@Query("select tg from TenantGateway tg join fetch tg.gateway g where tg.tenantId = :tenantId and tg.enabled = true "
			+ "and g.active = true order by g.code")
	List<TenantGateway> findUsableByTenantId(@Param("tenantId") Long tenantId);
}
