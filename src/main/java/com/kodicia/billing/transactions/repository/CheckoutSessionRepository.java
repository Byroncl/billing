package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.transactions.domain.CheckoutSession;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CheckoutSessionRepository extends JpaRepository<CheckoutSession, Long> {

	Optional<CheckoutSession> findByTokenHash(String tokenHash);

	Optional<CheckoutSession> findByPublicIdAndTenantId(UUID publicId, Long tenantId);
}
