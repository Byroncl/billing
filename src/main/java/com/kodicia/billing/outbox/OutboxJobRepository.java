package com.kodicia.billing.outbox;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxJobRepository extends JpaRepository<OutboxJob, Long> {

	/**
	 * Locks up to {@code limit} due PENDING jobs. {@code FOR UPDATE SKIP LOCKED} makes concurrent workers pass over
	 * rows another transaction already holds instead of blocking on them or taking them twice. Must run inside a
	 * transaction (the locks live until it ends).
	 */
	@Query(value = "select * from outbox_jobs where status = 'PENDING' and next_attempt_at <= :now "
			+ "order by next_attempt_at, id limit :limit for update skip locked", nativeQuery = true)
	List<OutboxJob> lockDue(@Param("now") Instant now, @Param("limit") int limit);

	Optional<OutboxJob> findByPublicId(UUID publicId);

	Optional<OutboxJob> findByTypeAndAggregateId(String type, Long aggregateId);

	boolean existsByTypeAndAggregateId(String type, Long aggregateId);

	List<OutboxJob> findByStatusAndLockedAtBefore(OutboxStatus status, Instant lockedBefore);
}
