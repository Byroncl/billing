package com.kodicia.billing.transactions.service;

import com.kodicia.billing.shared.DatabaseFailures;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes expired idempotency keys periodically. Not created when {@code kodicia.idempotency.cleanup-enabled=false}
 * (off in tests); like the other schedulers it runs only while scheduling is enabled ({@code kodicia.outbox.enabled}).
 */
@Component
@ConditionalOnProperty(name = "kodicia.idempotency.cleanup-enabled", havingValue = "true", matchIfMissing = true)
class IdempotencyCleanupScheduler {

	private static final Logger log = LoggerFactory.getLogger(IdempotencyCleanupScheduler.class);

	private final IdempotencyKeyCleanup cleanup;

	IdempotencyCleanupScheduler(IdempotencyKeyCleanup cleanup) {
		this.cleanup = cleanup;
	}

	@Scheduled(fixedDelayString = "${kodicia.idempotency.cleanup-interval-ms:3600000}")
	void run() {
		try {
			int removed = cleanup.deleteExpired();
			if (removed > 0) {
				log.info("Removed {} expired idempotency keys", removed);
			}
		}
		catch (RuntimeException e) {
			// Never lets the scheduler thread die. An outage is one collapsed WARN per interval, no stack trace.
			if (DatabaseFailures.isConnectionFailure(e)) {
				DatabaseFailures.report("idempotency cleanup", e);
			}
			else {
				log.warn("Idempotency key cleanup failed: {}", e.getClass().getSimpleName());
			}
		}
	}
}
