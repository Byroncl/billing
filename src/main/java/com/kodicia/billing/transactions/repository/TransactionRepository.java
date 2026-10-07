package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TransactionRepository extends JpaRepository<Transaction, Long>, JpaSpecificationExecutor<Transaction> {

	Optional<Transaction> findByPublicIdAndTenantId(UUID publicId, Long tenantId);

	/** The transaction created by paying a session (at most one: the column is unique). */
	Optional<Transaction> findByCheckoutSessionId(Long checkoutSessionId);

	/** Transactions of the tenant with one of the statuses created in {@code [from, to)}. */
	@Query("select count(t) from Transaction t where t.tenantId = :tenantId and t.status in :statuses "
			+ "and t.createdAt >= :from and t.createdAt < :to")
	long countInWindow(@Param("tenantId") Long tenantId, @Param("statuses") Collection<TransactionStatus> statuses,
			@Param("from") Instant from, @Param("to") Instant to);

	boolean existsByGatewayClientRef(String gatewayClientRef);

	/**
	 * Atomically claims the right to run an on-demand status check: stamps {@code last_checked_at = now} only when it was
	 * never set or is not after {@code notAfter}. Of any number of concurrent callers exactly one gets 1.
	 */
	@org.springframework.transaction.annotation.Transactional
	@Modifying(flushAutomatically = true)
	@Query("update Transaction t set t.lastCheckedAt = :now where t.id = :id "
			+ "and (t.lastCheckedAt is null or t.lastCheckedAt <= :notAfter)")
	int claimStatusCheck(@Param("id") Long id, @Param("now") Instant now, @Param("notAfter") Instant notAfter);

	/**
	 * Ids of transactions in one of {@code statuses} created before {@code cutoff} that have no job of {@code jobType}. Link
	 * transactions (they carry a gateway client ref) are verified, never charged, so they are excluded.
	 */
	@Query("select t.id from Transaction t where t.status in :statuses and t.createdAt < :cutoff "
			+ "and t.gatewayClientRef is null and not exists (select j.id from OutboxJob j where j.type = :jobType and j.aggregateId = t.id) "
			+ "order by t.createdAt")
	List<Long> findPendingWithoutJob(@Param("statuses") Collection<TransactionStatus> statuses, @Param("cutoff") Instant cutoff,
			@Param("jobType") String jobType, Pageable pageable);

	@Query("select coalesce(sum(t.amount), 0) from Transaction t where t.tenantId = :tenantId "
			+ "and t.status in :statuses and t.createdAt >= :from and t.createdAt < :to")
	BigDecimal sumInWindow(@Param("tenantId") Long tenantId, @Param("statuses") Collection<TransactionStatus> statuses,
			@Param("from") Instant from, @Param("to") Instant to);
}
