package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import java.util.List;
import java.util.Optional;
import org.springframework.data.repository.Repository;

/**
 * Storage of the append-only status history. It extends the marker {@link Repository} (not {@code JpaRepository}) on
 * purpose: only {@link #save} and read queries are exposed, there is no update and no delete, and a test guards that.
 * Events are written by the transaction recorder only.
 */
public interface TransactionEventRepository extends Repository<TransactionEvent, Long> {

	TransactionEvent save(TransactionEvent event);

	/** The timeline of one transaction: ordered by {@code occurred_at}, then by id (the order they were written). */
	List<TransactionEvent> findByTransactionIdOrderByOccurredAtAscIdAsc(Long transactionId);

	/** The first event of a type of one transaction (for example when it was APPROVED), oldest first; empty when there is none. */
	Optional<TransactionEvent> findFirstByTransactionIdAndEventTypeOrderByOccurredAtAscIdAsc(Long transactionId,
			EventType eventType);
}
