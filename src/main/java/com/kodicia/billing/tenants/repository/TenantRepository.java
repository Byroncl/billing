package com.kodicia.billing.tenants.repository;

import com.kodicia.billing.tenants.domain.Tenant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface TenantRepository extends JpaRepository<Tenant, Long>, JpaSpecificationExecutor<Tenant> {

	Optional<Tenant> findBySlug(String slug);

	Optional<Tenant> findByPublicId(UUID publicId);

	boolean existsBySlug(String slug);

	boolean existsByEmail(String email);

	boolean existsByEmailAndPublicIdNot(String email, UUID publicId);
}
