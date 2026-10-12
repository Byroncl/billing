package com.kodicia.billing.transactions.webhook;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** The refund delivery log: inserts by the handler, reads by the support views, deletes only by the retention clean-up. */
public interface RefundWebhookDeliveryRepository extends JpaRepository<RefundWebhookDelivery, Long> {

	/** The highest attempt number logged for an event, or 0. The next attempt is this plus one. */
	@Query("select coalesce(max(d.attemptNo), 0) from RefundWebhookDelivery d where d.eventId = :eventId")
	int lastAttemptNo(@Param("eventId") UUID eventId);

	/** The most recent 200 attempts of a refund, newest first (the support views show them oldest first). */
	List<RefundWebhookDelivery> findTop200ByRefundIdOrderByOccurredAtDescIdDesc(Long refundId);

	/** Whether any attempt of the refund was ever logged. */
	boolean existsByRefundId(Long refundId);

	/** The retention clean-up: removes every row that occurred before {@code cutoff}. */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query(value = "delete from refund_webhook_deliveries where occurred_at < :cutoff", nativeQuery = true)
	int deleteOccurredBefore(@Param("cutoff") Instant cutoff);
}
