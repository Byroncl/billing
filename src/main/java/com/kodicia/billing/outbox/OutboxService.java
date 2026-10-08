package com.kodicia.billing.outbox;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Short database transactions around the outbox table: enqueue (joins the caller's transaction so the job commits
 * or rolls back with the business change), claim, settle and stale-lock recovery. Never calls a handler.
 */
@Service
public class OutboxService {

	private final OutboxJobRepository jobs;
	private final OutboxProperties properties;
	private final OutboxBackoff backoff;
	private final Clock clock;

	public OutboxService(OutboxJobRepository jobs, OutboxProperties properties, Clock clock) {
		this.jobs = jobs;
		this.properties = properties;
		this.backoff = properties.backoffSchedule();
		this.clock = clock;
	}

	/**
	 * Inserts a job due now. Joins the caller's transaction. The unique (type, aggregate) key rejects a duplicate
	 * with {@link DataIntegrityViolationException}.
	 */
	@Transactional
	public OutboxJob enqueue(String type, Long aggregateId, Map<String, Object> payload) {
		return enqueue(type, aggregateId, payload, properties.maxAttempts());
	}

	/** Like {@link #enqueue(String, Long, Map)} with a job-type specific attempts limit (e.g. webhooks). */
	@Transactional
	public OutboxJob enqueue(String type, Long aggregateId, Map<String, Object> payload, int maxAttempts) {
		return jobs.saveAndFlush(OutboxJob.create(type, aggregateId, payload, maxAttempts, clock.instant()));
	}

	/**
	 * Like {@link #enqueue(String, Long, Map, int)} for a job whose first attempt is due after {@code firstDelay} and
	 * that ends at {@code deadlineAt} instead of after {@code maxAttempts} (see {@link OutboxJob}).
	 */
	@Transactional
	public OutboxJob enqueue(String type, Long aggregateId, Map<String, Object> payload, int maxAttempts,
			Duration firstDelay, Instant deadlineAt) {
		Instant now = clock.instant();
		return jobs.saveAndFlush(
				OutboxJob.create(type, aggregateId, payload, maxAttempts, now, now.plus(firstDelay), deadlineAt));
	}

	/**
	 * Like {@link #enqueue(String, Long, Map, int, Duration, Instant)} for a job whose first attempt is due at the exact instant
	 * {@code firstAttemptAt} (for example the slot of the link creation queue) instead of after a delay measured from now.
	 */
	@Transactional
	public OutboxJob enqueueAt(String type, Long aggregateId, Map<String, Object> payload, int maxAttempts,
			Instant firstAttemptAt, Instant deadlineAt) {
		return jobs.saveAndFlush(OutboxJob.create(type, aggregateId, payload, maxAttempts, clock.instant(),
				firstAttemptAt, deadlineAt));
	}

	/**
	 * Withdraws the job of (type, aggregate) when it is still PENDING (not claimed). Joins the caller's transaction.
	 *
	 * @return true when a pending job was cancelled; false when there is none or a worker already took it
	 */
	@Transactional
	public boolean cancelPending(String type, Long aggregateId) {
		return jobs.findByTypeAndAggregateId(type, aggregateId).filter(job -> job.getStatus() == OutboxStatus.PENDING)
				.map(job -> {
					job.cancel(clock.instant());
					jobs.saveAndFlush(job);
					return true;
				}).orElse(false);
	}

	/**
	 * Inserts the job unless one already exists for (type, aggregate), whatever its state. A concurrent insert that
	 * loses the unique-key race surfaces as {@link DataIntegrityViolationException} to the caller.
	 *
	 * @return true when a job was created
	 */
	@Transactional
	public boolean enqueueIfAbsent(String type, Long aggregateId) {
		if (jobs.existsByTypeAndAggregateId(type, aggregateId)) {
			return false;
		}
		enqueue(type, aggregateId, null);
		return true;
	}

	/** What {@link #makeDueNow} found and did. */
	public enum DueResult {
		/** The pending job was later and now runs at once. */
		MADE_DUE,
		/** The pending job was already due: it runs at the next poll anyway. */
		ALREADY_DUE,
		/** The job is claimed or finished: nothing was touched. */
		NOT_PENDING,
		/** The job waits for the reason the caller asked to respect: nothing was touched. */
		KEPT,
		/** There is no job of that type for the aggregate. */
		ABSENT
	}

	/**
	 * Makes the pending job of (type, aggregate) due now and stores the fixed {@code reason} in its {@code lastError} (a marker the
	 * handler can read). Joins the caller's transaction. A job that is claimed or finished is left alone, and so is a pending job
	 * whose {@code lastError} equals {@code keepWhenReason} (for example one that was promised a rate budget slot for later: running it
	 * earlier would bypass the budget). A concurrent claim by a worker surfaces as an optimistic locking failure to the caller.
	 */
	@Transactional
	public DueResult makeDueNow(String type, Long aggregateId, String reason, String keepWhenReason) {
		OutboxJob job = jobs.findByTypeAndAggregateId(type, aggregateId).orElse(null);
		if (job == null) {
			return DueResult.ABSENT;
		}
		if (job.getStatus() != OutboxStatus.PENDING) {
			return DueResult.NOT_PENDING;
		}
		if (keepWhenReason != null && keepWhenReason.equals(job.getLastError())) {
			return DueResult.KEPT;
		}
		boolean moved = job.dueNow(clock.instant(), reason);
		jobs.saveAndFlush(job);
		return moved ? DueResult.MADE_DUE : DueResult.ALREADY_DUE;
	}

	/** Claims up to {@code batch-size} due jobs: locks them (skip locked), marks them PROCESSING and commits. */
	@Transactional
	public List<OutboxJob> claimDue() {
		Instant now = clock.instant();
		List<OutboxJob> due = jobs.lockDue(now, properties.batchSize());
		due.forEach(job -> job.claim(now));
		return jobs.saveAllAndFlush(due);
	}

	/**
	 * Settles a claimed job in its own transaction. Ignored (false) when the job is no longer in the state this
	 * claim left it, e.g. a slow worker whose lock went stale and whose job was recovered and claimed again.
	 * {@code onExhausted} runs in the same transaction when the attempts run out.
	 */
	@Transactional
	public boolean settle(OutboxJob claimed, JobOutcome outcome, Consumer<OutboxJob> onExhausted) {
		OutboxJob job = stillClaimed(claimed);
		if (job == null) {
			return false;
		}
		Instant now = clock.instant();
		switch (outcome.kind()) {
			case DONE -> job.markDone(now);
			case SKIPPED -> job.markSkipped(now);
			case RETRY -> {
				Duration delay = outcome.delay() != null ? outcome.delay() : backoff.delayFor(job.getAttempts() + 1);
				// A deferral is a wait, not a failed attempt: it keeps the attempts counter (see OutboxJob#recordDeferral).
				boolean ended = outcome.deferral() ? job.recordDeferral(now, outcome.reason(), delay)
						: job.recordFailure(now, outcome.reason(), delay);
				if (ended) {
					onExhausted.accept(job);
				}
			}
		}
		jobs.saveAndFlush(job);
		return true;
	}

	/** Settles a claimed job as DEAD with a sanitized reason (unknown job type). */
	@Transactional
	public boolean settleDead(OutboxJob claimed, String reason) {
		OutboxJob job = stillClaimed(claimed);
		if (job == null) {
			return false;
		}
		job.markDead(clock.instant(), reason);
		jobs.saveAndFlush(job);
		return true;
	}

	/**
	 * Puts PROCESSING jobs whose lock is older than {@code stale-lock-minutes} back to PENDING, flagged doubtful
	 * (the dead worker may have reached the external system), with attempts unchanged.
	 *
	 * @return how many jobs were recovered
	 */
	@Transactional
	public int requeueStale() {
		Instant now = clock.instant();
		Instant cutoff = now.minus(Duration.ofMinutes(properties.staleLockMinutes()));
		List<OutboxJob> stale = jobs.findByStatusAndLockedAtBefore(OutboxStatus.PROCESSING, cutoff);
		stale.forEach(job -> job.requeueStale(now));
		jobs.saveAllAndFlush(stale);
		return stale.size();
	}

	private OutboxJob stillClaimed(OutboxJob claimed) {
		return jobs.findById(claimed.getId())
				.filter(job -> job.getStatus() == OutboxStatus.PROCESSING
						&& Objects.equals(job.getVersion(), claimed.getVersion()))
				.orElse(null);
	}
}
