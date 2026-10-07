package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.transactions.domain.CheckoutSession;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CheckoutSessionRepository extends JpaRepository<CheckoutSession, Long> {

	Optional<CheckoutSession> findByTokenHash(String tokenHash);

	Optional<CheckoutSession> findByPublicIdAndTenantId(UUID publicId, Long tenantId);

	/** The owning tenant as a plain value, without loading (or caching) the session entity. */
	@Query("select s.tenantId from CheckoutSession s where s.id = :id")
	Optional<Long> findTenantIdById(@Param("id") Long id);
}
