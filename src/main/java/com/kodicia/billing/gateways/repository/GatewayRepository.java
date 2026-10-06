package com.kodicia.billing.gateways.repository;

import com.kodicia.billing.gateways.domain.Gateway;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface GatewayRepository extends JpaRepository<Gateway, Long>, JpaSpecificationExecutor<Gateway> {

	Optional<Gateway> findByPublicId(UUID publicId);

	boolean existsByCode(String code);

	boolean existsByCodeAndPublicIdNot(String code, UUID publicId);
}
