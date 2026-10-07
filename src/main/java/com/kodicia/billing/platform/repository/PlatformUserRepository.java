package com.kodicia.billing.platform.repository;

import com.kodicia.billing.platform.domain.PlatformUser;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface PlatformUserRepository extends JpaRepository<PlatformUser, Long>, JpaSpecificationExecutor<PlatformUser> {

	/** Exact match: emails are stored lowercase, callers normalize first. */
	Optional<PlatformUser> findByEmail(String email);

	Optional<PlatformUser> findByPublicId(UUID publicId);

	boolean existsByEmail(String email);

	boolean existsByEmailAndPublicIdNot(String email, UUID publicId);

	/** The per-request liveness check of the protection filter: one cheap query, no entity loaded. */
	boolean existsByPublicIdAndActiveTrueAndBlockedFalse(UUID publicId);

	/** Does not touch the version, so a concurrent login never conflicts with an administrative update. */
	@Transactional
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("update PlatformUser u set u.lastLoginAt = :at where u.id = :id")
	void recordLogin(@Param("id") Long id, @Param("at") Instant at);
}
