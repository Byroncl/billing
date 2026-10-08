package com.kodicia.billing.transactions.webhook;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Writes the delivery log. Each attempt is ONE row inserted in its own short transaction ({@code REQUIRES_NEW}), separate
 * from anything else, so that a failure here can neither fail nor retry the delivery: every failure is swallowed and
 * reported as one WARN line with the exception class only (the message could hold values from the database driver). The
 * attempt number continues the sequence of the event, so a later redelivery of the same event keeps counting.
 */
@Component
public class WebhookDeliveryLogService implements WebhookDeliveryLog {

	private static final Logger log = LoggerFactory.getLogger(WebhookDeliveryLogService.class);

	private final WebhookDeliveryRepository deliveries;
	private final TransactionTemplate transaction;

	public WebhookDeliveryLogService(WebhookDeliveryRepository deliveries, PlatformTransactionManager transactionManager) {
		this.deliveries = deliveries;
		this.transaction = new TransactionTemplate(transactionManager);
		this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	/** One short read; an unreadable log answers false (the delivery is never held back by it). */
	@Override
	public boolean hasPreviousAttempt(Long transactionId) {
		try {
			return deliveries.existsByTransactionId(transactionId);
		}
		catch (RuntimeException e) {
			log.warn("Could not read the webhook delivery log: {}", e.getClass().getSimpleName());
			return false;
		}
	}

	@Override
	public void record(DeliveryAttempt attempt) {
		try {
			transaction.executeWithoutResult(status -> {
				int attemptNo = deliveries.lastAttemptNo(attempt.eventId()) + 1;
				deliveries.saveAndFlush(WebhookDelivery.create(attempt.transactionId(), attempt.eventId(),
						attempt.eventType(), attemptNo, attempt.outcome(), attempt.httpStatus(),
						(int) Math.min(attempt.durationMs(), Integer.MAX_VALUE), attempt.occurredAt()));
			});
		}
		catch (RuntimeException e) {
			log.warn("Could not record a webhook delivery attempt: {}", e.getClass().getSimpleName());
		}
	}
}
