package com.kodicia.billing.outbox;

import com.kodicia.billing.shared.DatabaseFailures;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Claims due jobs (short transaction), runs each handler OUTSIDE any transaction, then settles each job in its own
 * short transaction. Safe to run on several instances: claims use {@code FOR UPDATE SKIP LOCKED}. Invoked by the
 * scheduler, or directly (deterministically) from tests.
 */
@Component
public class OutboxWorker {

	private static final Logger log = LoggerFactory.getLogger(OutboxWorker.class);

	private final OutboxService service;
	private final Map<String, OutboxJobHandler> handlers = new HashMap<>();

	public OutboxWorker(OutboxService service, List<OutboxJobHandler> handlerBeans) {
		this.service = service;
		for (OutboxJobHandler handler : handlerBeans) {
			if (handlers.putIfAbsent(handler.type(), handler) != null) {
				throw new IllegalStateException("Duplicate outbox handler for type " + handler.type());
			}
		}
	}

	/** Processes one batch of due jobs and returns how many were claimed. */
	public int runOnce() {
		List<OutboxJob> claimed = service.claimDue();
		for (OutboxJob job : claimed) {
			process(job);
		}
		return claimed.size();
	}

	private void process(OutboxJob job) {
		try {
			OutboxJobHandler handler = handlers.get(job.getType());
			if (handler == null) {
				service.settleDead(job, "No handler registered for job type " + job.getType());
				return;
			}
			JobOutcome outcome;
			try {
				outcome = handler.handle(job);
			}
			catch (RuntimeException e) {
				// Only the exception class is kept: its message may contain secrets from an external system.
				outcome = JobOutcome.retry("Unexpected error: " + e.getClass().getSimpleName());
			}
			if (outcome == null) {
				outcome = JobOutcome.retry("Handler returned no outcome");
			}
			service.settle(job, outcome, handler::onExhausted);
		}
		catch (RuntimeException e) {
			// Settling failed: the job stays PROCESSING and the stale-lock recovery will pick it up again.
			if (DatabaseFailures.isConnectionFailure(e)) {
				DatabaseFailures.report("outbox settle", e);
				return;
			}
			log.warn("Could not settle outbox job {} ({}): {}", job.getId(), job.getType(), e.getClass().getSimpleName());
		}
	}
}
