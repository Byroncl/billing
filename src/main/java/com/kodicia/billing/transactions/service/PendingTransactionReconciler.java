package com.kodicia.billing.transactions.service;

import com.kodicia.billing.outbox.OutboxProperties;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

/**
 * Recovers charges that would otherwise stay in flight forever: (a) puts stale PROCESSING jobs back in the queue and
 * (b) queues a CHARGE job for in-flight transactions (every in-flight status) older than {@code reconcile-after-minutes} that have no job
 * row at all (legacy rows or a lost job). Jobs in any state, including DONE and SKIPPED, are never recreated: the
 * unique (type, aggregate) key guarantees at most one job per transaction. It never changes a status (so it writes no
 * history event): only the jobs it queues do.
 */
@Component
public class PendingTransactionReconciler {

	private static final Logger log = LoggerFactory.getLogger(PendingTransactionReconciler.class);
	private static final int BATCH = 100;

	/** What one reconciliation pass did. */
	public record Result(int requeued, int created) {
	}

	private final OutboxService outbox;
	private final TransactionRepository transactions;
	private final OutboxProperties properties;
	private final Clock clock;

	public PendingTransactionReconciler(OutboxService outbox, TransactionRepository transactions,
			OutboxProperties properties, Clock clock) {
		this.outbox = outbox;
		this.transactions = transactions;
		this.properties = properties;
		this.clock = clock;
	}

	public Result reconcile() {
		int requeued = outbox.requeueStale();
		Instant cutoff = clock.instant().minus(Duration.ofMinutes(properties.reconcileAfterMinutes()));
		List<Long> orphans = transactions.findPendingWithoutJob(TransactionStatus.IN_FLIGHT, cutoff,
				ChargeJobHandler.TYPE, PageRequest.of(0, BATCH));
		int created = 0;
		for (Long transactionId : orphans) {
			try {
				if (outbox.enqueueIfAbsent(ChargeJobHandler.TYPE, transactionId)) {
					created++;
				}
			}
			catch (DataIntegrityViolationException e) {
				// Another instance created the job first: exactly what we wanted.
			}
		}
		if (requeued > 0 || created > 0) {
			log.info("Charge reconciliation: {} stale jobs requeued, {} missing jobs created", requeued, created);
		}
		return new Result(requeued, created);
	}
}
