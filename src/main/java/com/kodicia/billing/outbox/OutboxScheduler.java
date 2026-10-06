package com.kodicia.billing.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Polls the outbox. Not created at all when {@code kodicia.outbox.enabled=false}. */
@Component
@ConditionalOnProperty(name = "kodicia.outbox.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxScheduler {

	private static final Logger log = LoggerFactory.getLogger(OutboxScheduler.class);

	private final OutboxWorker worker;

	public OutboxScheduler(OutboxWorker worker) {
		this.worker = worker;
	}

	@Scheduled(fixedDelayString = "${kodicia.outbox.poll-interval-ms:2000}")
	public void poll() {
		try {
			worker.runOnce();
		}
		catch (RuntimeException e) {
			log.warn("Outbox poll failed: {}", e.getClass().getSimpleName());
		}
	}
}
