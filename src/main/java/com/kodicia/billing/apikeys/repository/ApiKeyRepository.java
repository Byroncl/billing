package com.kodicia.billing.apikeys.repository;

import com.kodicia.billing.apikeys.domain.ApiKey;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ApiKeyRepository extends JpaRepository<ApiKey, Long>, JpaSpecificationExecutor<ApiKey> {

	Optional<ApiKey> findByPublicIdAndTenantId(UUID publicId, Long tenantId);

	/** Authentication lookup by the SHA-256 hex of the secret (never by the raw secret). */
	Optional<ApiKey> findByKeyHash(String keyHash);

	/** Widget lookup: exact match on the stored public key. */
	Optional<ApiKey> findByPublicKey(String publicKey);

	/** Records usage without touching {@code version} or {@code updated_at} (bulk update, no entity write). */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("update ApiKey k set k.lastUsedAt = :at where k.id = :id")
	int touchLastUsed(@Param("id") Long id, @Param("at") Instant at);
}
