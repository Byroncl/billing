package com.kodicia.billing.platform.repository;

import com.kodicia.billing.platform.domain.PlatformUser;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface PlatformUserRepository extends JpaRepository<PlatformUser, Long>, JpaSpecificationExecutor<PlatformUser> {

	/** Exact match: emails are stored lowercase, callers normalize first. */
	Optional<PlatformUser> findByEmail(String email);

	Optional<PlatformUser> findByPublicId(UUID publicId);

	/**
	 * The user under a row lock (JPQL on purpose: the lock timeout hint applies to entity queries, never to a native
	 * {@code for update}). Used by every operation that can reduce the set of active SUPER_ADMIN holders, so that nobody can
	 * grant a role to, activate or unblock the same user while it is being demoted, deactivated or blocked (see
	 * {@code LastSuperAdminGuard}). A lock that cannot be taken within 10 s is the usual lock timeout (503).
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "10000"))
	@Query("select u from PlatformUser u where u.publicId = :publicId")
	Optional<PlatformUser> findByPublicIdForUpdate(@Param("publicId") UUID publicId);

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
