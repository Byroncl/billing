package com.kodicia.billing.transactions.webhook;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Writes the refund delivery log, exactly like {@link WebhookDeliveryLogService}: each attempt is ONE row inserted in its own
 * short transaction ({@code REQUIRES_NEW}), and every failure is swallowed and reported as one WARN line with the exception class
 * only, so a failure here can neither fail nor retry the delivery. The attempt number continues the sequence of the event, so a
 * later redelivery keeps counting.
 */
@Component
public class RefundWebhookDeliveryLogService implements RefundWebhookDeliveryLog {

	private static final Logger log = LoggerFactory.getLogger(RefundWebhookDeliveryLogService.class);

	private final RefundWebhookDeliveryRepository deliveries;
	private final TransactionTemplate transaction;

	public RefundWebhookDeliveryLogService(RefundWebhookDeliveryRepository deliveries,
			PlatformTransactionManager transactionManager) {
		this.deliveries = deliveries;
		this.transaction = new TransactionTemplate(transactionManager);
		this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	/** One short read; an unreadable log answers false (the delivery is never held back by it). */
	@Override
	public boolean hasPreviousAttempt(Long refundId) {
		try {
			return deliveries.existsByRefundId(refundId);
		}
		catch (RuntimeException e) {
			log.warn("Could not read the refund webhook delivery log: {}", e.getClass().getSimpleName());
			return false;
		}
	}

	@Override
	public void record(RefundDeliveryAttempt attempt) {
		try {
			transaction.executeWithoutResult(status -> {
				int attemptNo = deliveries.lastAttemptNo(attempt.eventId()) + 1;
				deliveries.saveAndFlush(RefundWebhookDelivery.create(attempt.refundId(), attempt.eventId(), attempt.eventType(),
						attemptNo, attempt.outcome(), attempt.httpStatus(),
						(int) Math.min(attempt.durationMs(), Integer.MAX_VALUE), attempt.occurredAt()));
			});
		}
		catch (RuntimeException e) {
			log.warn("Could not record a refund webhook delivery attempt: {}", e.getClass().getSimpleName());
		}
	}
}
