package com.kodicia.billing.users.repository;

import com.kodicia.billing.users.domain.User;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long>, JpaSpecificationExecutor<User> {

	Optional<User> findByPublicIdAndTenantId(UUID publicId, Long tenantId);

	/**
	 * The user's row, locked for the rest of the transaction (JPQL {@code PESSIMISTIC_WRITE} with the lock-timeout hint, like
	 * {@code PlatformUserRepository.findByPublicIdForUpdate}): every operation that can REDUCE a tenant's set of active OWNERs
	 * takes it first, so nobody can grant the role to, activate or unblock the same user meanwhile (see {@code
	 * LastTenantOwnerGuard}). A lock that cannot be taken within 10 s is the usual lock timeout (503).
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "10000"))
	@Query("select u from User u where u.publicId = :publicId and u.tenantId = :tenantId")
	Optional<User> findByPublicIdAndTenantIdForUpdate(@Param("publicId") UUID publicId, @Param("tenantId") Long tenantId);

	/** The same, for a caller that already resolved the user inside its tenant (the tenant check is the caller's). */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "10000"))
	@Query("select u from User u where u.publicId = :publicId")
	Optional<User> findByPublicIdForUpdate(@Param("publicId") UUID publicId);

	boolean existsByEmail(String email);

	boolean existsByEmailAndPublicIdNot(String email, UUID publicId);
}
