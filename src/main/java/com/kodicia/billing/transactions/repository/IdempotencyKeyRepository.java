package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.transactions.domain.IdempotencyKey;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, Long> {

	Optional<IdempotencyKey> findByTenantIdAndIdemKey(Long tenantId, String idemKey);

	/** Removes one record by id and flushes pending changes first, so a following insert sees the freed key. */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("delete from IdempotencyKey k where k.id = :id")
	int deleteByRecordId(@Param("id") Long id);

	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("delete from IdempotencyKey k where k.expiresAt <= :now")
	int deleteExpired(@Param("now") Instant now);
}
