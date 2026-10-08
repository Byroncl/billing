package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundStatus;
import com.kodicia.billing.transactions.domain.RequesterKind;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefundRepository extends JpaRepository<Refund, Long> {

	Optional<Refund> findByPublicIdAndTenantId(UUID publicId, Long tenantId);

	/** A refund of any tenant (staff only: the merchant paths always use {@link #findByPublicIdAndTenantId}). */
	Optional<Refund> findByPublicId(UUID publicId);

	/**
	 * The internal id of the transaction a refund belongs to, WITHOUT loading the refund: the settlement needs it to take the
	 * transaction's row lock BEFORE it reads the refund's state (a refund entity loaded earlier in the same persistence context
	 * would be stale).
	 */
	@Query("select r.transactionId from Refund r where r.id = :id")
	Optional<Long> findTransactionIdById(@Param("id") Long id);

	/** The refunds of one transaction, oldest first. */
	List<Refund> findByTransactionIdOrderByCreatedAtAscIdAsc(Long transactionId);

	/** The refund a requester already created with this idempotency key (at most one: the pair is unique). */
	Optional<Refund> findByRequestedByKindAndRequestedByIdAndIdempotencyKey(RequesterKind kind, Long requestedById,
			String idempotencyKey);

	/**
	 * The amount reserved by the refunds of a transaction that are still in one of {@code statuses} (REQUESTED and PROCESSING: see
	 * {@link RefundStatus#IN_FLIGHT}). Read under the transaction's row lock, so the figure cannot change while a request decides what
	 * is still refundable. Zero when there is none.
	 */
	@Query("select coalesce(sum(r.amount), 0) from Refund r where r.transactionId = :transactionId and r.status in :statuses")
	BigDecimal sumByTransactionAndStatus(@Param("transactionId") Long transactionId,
			@Param("statuses") Collection<RefundStatus> statuses);

	/**
	 * The same reservation for a whole page of transactions at once: one row (transaction id, sum) per transaction that has at
	 * least one refund in {@code statuses}. For display only (the view of a page of transactions): one statement whatever the page.
	 */
	@Query("select r.transactionId, sum(r.amount) from Refund r where r.transactionId in :transactionIds "
			+ "and r.status in :statuses group by r.transactionId")
	List<Object[]> sumByTransactionsAndStatus(@Param("transactionIds") Collection<Long> transactionIds,
			@Param("statuses") Collection<RefundStatus> statuses);
}
