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

	/** A transaction of any tenant (staff only: the merchant paths always use {@link #findByPublicIdAndTenantId}). */
	Optional<Transaction> findByPublicId(UUID publicId);

	/** The transaction created by paying a session (at most one: the column is unique). */
	Optional<Transaction> findByCheckoutSessionId(Long checkoutSessionId);

	/** Transactions of the tenant with one of the statuses created in {@code [from, to)}. */
	@Query("select count(t) from Transaction t where t.tenantId = :tenantId and t.status in :statuses "
			+ "and t.createdAt >= :from and t.createdAt < :to")
	long countInWindow(@Param("tenantId") Long tenantId, @Param("statuses") Collection<TransactionStatus> statuses,
			@Param("from") Instant from, @Param("to") Instant to);

	boolean existsByGatewayClientRef(String gatewayClientRef);

	/**
	 * The transaction of a tenant gateway by the short reference the provider knows it by (the reference is unique, the gateway
	 * is part of the lookup so a key of one tenant can never reach the transaction of another).
	 */
	Optional<Transaction> findByTenantGatewayIdAndGatewayClientRef(Long tenantGatewayId, String gatewayClientRef);

	/**
	 * How many transactions of the gateway are ahead of a queued one: QUEUED, with an earlier slot or the same slot and a smaller
	 * id (strict first come, first served). One count statement served by {@code idx_transactions_queue_position}.
	 */
	@Query("select count(t) from Transaction t where t.tenantGatewayId = :gatewayId and t.status = :queued "
			+ "and (t.linkSlotAt < :slot or (t.linkSlotAt = :slot and t.id < :id))")
	long countQueuedAhead(@Param("gatewayId") Long gatewayId, @Param("queued") TransactionStatus queued,
			@Param("slot") Instant slot, @Param("id") Long id);

	/**
	 * Moves the slot of a transaction that is still QUEUED (its link creation was rate limited by the provider and is retried
	 * later). A repository update on purpose: {@code link_slot_at} is not updatable through the entity, which has no mutator for
	 * it. Returns 0 when the transaction is no longer QUEUED (it was finalized meanwhile): nothing changes then.
	 */
	@org.springframework.transaction.annotation.Transactional
	@Modifying(flushAutomatically = true)
	@Query("update Transaction t set t.linkSlotAt = :slot where t.id = :id and t.status = :queued")
	int updateQueuedLinkSlot(@Param("id") Long id, @Param("slot") Instant slot, @Param("queued") TransactionStatus queued);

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

	/**
	 * The amount the limits count in a window: NET of refunds (each transaction counts its amount minus what COMPLETED refunds gave
	 * back), by the month of the ORIGINAL transaction. The count of transactions is not reduced by refunds.
	 */
	@Query("select coalesce(sum(t.amount - t.refundedAmount), 0) from Transaction t where t.tenantId = :tenantId "
			+ "and t.status in :statuses and t.createdAt >= :from and t.createdAt < :to")
	BigDecimal sumInWindow(@Param("tenantId") Long tenantId, @Param("statuses") Collection<TransactionStatus> statuses,
			@Param("from") Instant from, @Param("to") Instant to);

	/**
	 * The three figures of a window in ONE statement: the count of transactions, their NET amount (amount minus refunded) and
	 * the refunded part (what COMPLETED refunds gave back), all by the month of the ORIGINAL transaction. A single row.
	 */
	@Query("select count(t), coalesce(sum(t.amount - t.refundedAmount), 0), coalesce(sum(t.refundedAmount), 0) "
			+ "from Transaction t where t.tenantId = :tenantId and t.status in :statuses and t.createdAt >= :from "
			+ "and t.createdAt < :to")
	List<Object[]> usageInWindow(@Param("tenantId") Long tenantId, @Param("statuses") Collection<TransactionStatus> statuses,
			@Param("from") Instant from, @Param("to") Instant to);
}
