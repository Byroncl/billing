package com.kodicia.billing.crypto;

import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobHandler;
import com.kodicia.billing.shared.DatabaseFailures;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The outbox job of a re-encryption run (type {@code REENCRYPT}, aggregate id = the internal run id, no payload).
 *
 * <p><b>One step per execution, then it defers.</b> Each execution runs ONE step ({@link ReencryptionExecutor#step}: a single
 * batch of at most {@code batchSize} rows in one short transaction) and answers a deferral, so the same job comes back after a
 * short delay. The outbox worker is therefore never occupied for more than one batch and keeps serving charges and webhooks in
 * between. A deferral is not a failed attempt (the job carries a deadline instead of an attempts limit, see
 * {@link RotationRunService}), so a long run never exhausts its attempts.
 *
 * <p>Idempotent and resumable: all progress lives in the run record, committed together with the rows of each batch, so a replay
 * (restart, stale-lock recovery, two instances) continues from the stored state. Another instance already inside a batch of the
 * run answers BUSY: a short deferral, no work. A database outage is a deferral too, with one collapsed WARN and no stack trace
 * (the shared resilience rules); nothing was committed, so no wrong state exists. An unexpected error retries with a fixed
 * reason; after {@value #MAX_STEP_FAILURES} such failed attempts the run is FAILED instead of retrying until the deadline.
 * Never logs or stores a secret: reasons are fixed texts.
 */
@Component
public class ReencryptJobHandler implements OutboxJobHandler {

	public static final String TYPE = "REENCRYPT";
	/** Unexpected (non-outage) failures tolerated before the run is failed. */
	public static final int MAX_STEP_FAILURES = 8;

	static final Duration NEXT_BATCH_DELAY = Duration.ofSeconds(1);
	static final Duration BUSY_DELAY = Duration.ofSeconds(5);
	static final Duration OUTAGE_DELAY = Duration.ofSeconds(30);

	private static final Logger log = LoggerFactory.getLogger(ReencryptJobHandler.class);

	private final ReencryptionExecutor executor;
	private final RotationRunService runs;

	public ReencryptJobHandler(ReencryptionExecutor executor, RotationRunService runs) {
		this.executor = executor;
		this.runs = runs;
	}

	@Override
	public String type() {
		return TYPE;
	}

	@Override
	public JobOutcome handle(OutboxJob job) {
		try {
			return switch (executor.step(job.getAggregateId())) {
				case FINISHED -> JobOutcome.done();
				case MORE -> JobOutcome.defer("Re-encryption in progress", NEXT_BATCH_DELAY);
				case BUSY -> JobOutcome.defer("Another instance is processing a batch", BUSY_DELAY);
			};
		}
		catch (RuntimeException e) {
			if (DatabaseFailures.isConnectionFailure(e)) {
				DatabaseFailures.report("re-encryption job", e);
				return JobOutcome.defer("Database unavailable", OUTAGE_DELAY);
			}
			// Only the exception class is kept: its message could carry text from a lower layer.
			if (job.getAttempts() >= MAX_STEP_FAILURES) {
				log.warn("Re-encryption step failed repeatedly ({}); the run is failed", e.getClass().getSimpleName());
				runs.failRun(job.getAggregateId(), RotationRun.ERROR_STEP_FAILED);
				return JobOutcome.done();
			}
			log.warn("Re-encryption step failed: {}", e.getClass().getSimpleName());
			return JobOutcome.retry("REENCRYPT_STEP_FAILED");
		}
	}

	/** The job deadline passed with the run still active: it is failed so the single active slot is free again. */
	@Override
	public void onExhausted(OutboxJob job) {
		runs.failRun(job.getAggregateId(), RotationRun.ERROR_DEADLINE);
	}
}
