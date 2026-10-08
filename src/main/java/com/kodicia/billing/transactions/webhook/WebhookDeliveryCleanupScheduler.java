package com.kodicia.billing.transactions.webhook;

import com.kodicia.billing.shared.DatabaseFailures;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the delivery log retention periodically. Not created when {@code kodicia.webhooks.deliveries-cleanup-enabled=false}
 * (off in tests); like the other schedulers it runs only while scheduling is enabled ({@code kodicia.outbox.enabled}).
 */
@Component
@ConditionalOnProperty(name = "kodicia.webhooks.deliveries-cleanup-enabled", havingValue = "true", matchIfMissing = true)
class WebhookDeliveryCleanupScheduler {

	private static final Logger log = LoggerFactory.getLogger(WebhookDeliveryCleanupScheduler.class);

	private final WebhookDeliveryCleanup cleanup;

	WebhookDeliveryCleanupScheduler(WebhookDeliveryCleanup cleanup) {
		this.cleanup = cleanup;
	}

	@Scheduled(fixedDelayString = "${kodicia.webhooks.deliveries-cleanup-interval-ms:3600000}")
	void run() {
		try {
			int removed = cleanup.deleteExpired();
			if (removed > 0) {
				log.info("Removed {} webhook delivery log rows past the retention", removed);
			}
		}
		catch (RuntimeException e) {
			// Never lets the scheduler thread die. An outage is one collapsed WARN per interval, no stack trace.
			if (DatabaseFailures.isConnectionFailure(e)) {
				DatabaseFailures.report("webhook delivery cleanup", e);
			}
			else {
				log.warn("Webhook delivery cleanup failed: {}", e.getClass().getSimpleName());
			}
		}
	}
}
