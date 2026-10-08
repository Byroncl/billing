package com.kodicia.billing.outbox;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A unit of work recorded in the same database transaction as the change that caused it. State machine:
 * PENDING -> PROCESSING (claim) -> DONE | SKIPPED | DEAD, or back to PENDING when retried or recovered from a stale
 * lock. Never holds secrets: the payload is for non-sensitive data only and {@code lastError} is sanitized.
 */
@Entity
@Table(name = "outbox_jobs")
public class OutboxJob {

	static final int MAX_ERROR_LENGTH = 500;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, updatable = false, length = 30)
	private String type;

	/** Id of the aggregate the job works on (the transaction id for CHARGE). */
	@Column(name = "aggregate_id", nullable = false, updatable = false)
	private Long aggregateId;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(updatable = false)
	private Map<String, Object> payload;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 15)
	private OutboxStatus status;

	@Column(nullable = false)
	private int attempts;

	@Column(name = "max_attempts", nullable = false, updatable = false)
	private int maxAttempts;

	@Column(name = "next_attempt_at", nullable = false)
	private Instant nextAttemptAt;

	@Column(name = "locked_at")
	private Instant lockedAt;

	/** True when the job was recovered from a stale lock: the previous attempt may have reached the gateway. */
	@Column(nullable = false)
	private boolean doubtful;

	/**
	 * Optional hard deadline. A job with a deadline is not bounded by {@code maxAttempts}: it retries (with the delays
	 * its handler asks for, never scheduled past the deadline) until the deadline passes, then goes DEAD.
	 */
	@Column(name = "deadline_at", updatable = false)
	private Instant deadlineAt;

	@Column(name = "last_error", length = MAX_ERROR_LENGTH)
	private String lastError;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected OutboxJob() {
	}

	public static OutboxJob create(String type, Long aggregateId, Map<String, Object> payload, int maxAttempts,
			Instant now) {
		OutboxJob job = new OutboxJob();
		job.type = type;
		job.aggregateId = aggregateId;
		job.payload = payload;
		job.status = OutboxStatus.PENDING;
		job.maxAttempts = maxAttempts;
		job.nextAttemptAt = now;
		job.createdAt = now;
		job.updatedAt = now;
		return job;
	}

	/** A job whose first attempt is due at {@code firstAttemptAt} and that may carry a {@code deadlineAt}. */
	public static OutboxJob create(String type, Long aggregateId, Map<String, Object> payload, int maxAttempts,
			Instant now, Instant firstAttemptAt, Instant deadlineAt) {
		OutboxJob job = create(type, aggregateId, payload, maxAttempts, now);
		job.nextAttemptAt = firstAttemptAt;
		job.deadlineAt = deadlineAt;
		return job;
	}

	/** PENDING -> SKIPPED: withdraws a job that has not been claimed yet (terminal). */
	public void cancel(Instant now) {
		require(OutboxStatus.PENDING);
		this.status = OutboxStatus.SKIPPED;
		this.updatedAt = now;
	}

	/**
	 * Makes a PENDING job due now: moves its next attempt to {@code now} when it was later (never later when it already was due) and
	 * stores the fixed {@code reason} in {@code lastError}, which the handler may read as a marker for why it runs now. Not an
	 * attempt: the attempts counter, the status and the deadline are unchanged. A claimed job is refused.
	 *
	 * @return true when the next attempt was moved, false when the job was already due
	 */
	public boolean dueNow(Instant now, String reason) {
		require(OutboxStatus.PENDING);
		boolean moved = nextAttemptAt.isAfter(now);
		if (moved) {
			this.nextAttemptAt = now;
		}
		this.lastError = truncate(reason);
		this.updatedAt = now;
		return moved;
	}

	/** PENDING -> PROCESSING. */
	public void claim(Instant now) {
		require(OutboxStatus.PENDING);
		this.status = OutboxStatus.PROCESSING;
		this.lockedAt = now;
		this.updatedAt = now;
	}

	/** PROCESSING -> DONE. */
	public void markDone(Instant now) {
		finish(OutboxStatus.DONE, now);
	}

	/** PROCESSING -> SKIPPED (deliberately not processed; terminal). */
	public void markSkipped(Instant now) {
		finish(OutboxStatus.SKIPPED, now);
	}

	/** PROCESSING -> DEAD with a sanitized reason. */
	public void markDead(Instant now, String reason) {
		finish(OutboxStatus.DEAD, now);
		this.lastError = truncate(reason);
	}

	/**
	 * Records a failed attempt. Goes back to PENDING due after {@code delay}, or to DEAD when the attempts reach
	 * {@code maxAttempts}.
	 *
	 * @return true when the job is now DEAD
	 */
	public boolean recordFailure(Instant now, String reason, Duration delay) {
		require(OutboxStatus.PROCESSING);
		this.attempts++;
		this.lastError = truncate(reason);
		this.lockedAt = null;
		this.updatedAt = now;
		if (deadlineAt != null) {
			if (!now.isBefore(deadlineAt)) {
				this.status = OutboxStatus.DEAD;
				return true;
			}
			this.status = OutboxStatus.PENDING;
			Instant next = now.plus(delay);
			this.nextAttemptAt = next.isAfter(deadlineAt) ? deadlineAt : next;
			return false;
		}
		if (attempts >= maxAttempts) {
			this.status = OutboxStatus.DEAD;
			return true;
		}
		this.status = OutboxStatus.PENDING;
		this.nextAttemptAt = now.plus(delay);
		return false;
	}

	/**
	 * Records a DEFERRAL: the job waits {@code delay} and is tried again, but this is NOT a failed attempt: {@code attempts} (and
	 * so any schedule that depends on it) is unchanged, the deadline is unchanged, only {@code next_attempt_at} moves (clamped to
	 * the deadline, which still ends the job exactly as for a failed attempt). A job WITHOUT a deadline has nothing to stop a
	 * deferral from repeating forever, so for it a deferral counts as a failed attempt ({@link #recordFailure}).
	 *
	 * @return true when the job is now DEAD
	 */
	public boolean recordDeferral(Instant now, String reason, Duration delay) {
		if (deadlineAt == null) {
			return recordFailure(now, reason, delay);
		}
		require(OutboxStatus.PROCESSING);
		this.lastError = truncate(reason);
		this.lockedAt = null;
		this.updatedAt = now;
		if (!now.isBefore(deadlineAt)) {
			this.status = OutboxStatus.DEAD;
			return true;
		}
		this.status = OutboxStatus.PENDING;
		Instant next = now.plus(delay);
		this.nextAttemptAt = next.isAfter(deadlineAt) ? deadlineAt : next;
		return false;
	}

	/** PROCESSING -> PENDING after a stale lock: attempts unchanged, flagged doubtful, due immediately. */
	public void requeueStale(Instant now) {
		require(OutboxStatus.PROCESSING);
		this.status = OutboxStatus.PENDING;
		this.lockedAt = null;
		this.doubtful = true;
		this.nextAttemptAt = now;
		this.updatedAt = now;
	}

	private void finish(OutboxStatus terminal, Instant now) {
		require(OutboxStatus.PROCESSING);
		this.status = terminal;
		this.lockedAt = null;
		this.updatedAt = now;
	}

	private void require(OutboxStatus expected) {
		if (status != expected) {
			throw new IllegalStateException("Outbox job is " + status + ", expected " + expected);
		}
	}

	private static String truncate(String reason) {
		if (reason == null) {
			return null;
		}
		return reason.length() <= MAX_ERROR_LENGTH ? reason : reason.substring(0, MAX_ERROR_LENGTH);
	}


	public Long getId() {
		return id;
	}

	public String getType() {
		return type;
	}

	public Long getAggregateId() {
		return aggregateId;
	}

	public Map<String, Object> getPayload() {
		return payload;
	}

	public OutboxStatus getStatus() {
		return status;
	}

	public int getAttempts() {
		return attempts;
	}

	public int getMaxAttempts() {
		return maxAttempts;
	}

	public Instant getNextAttemptAt() {
		return nextAttemptAt;
	}

	public Instant getLockedAt() {
		return lockedAt;
	}

	public boolean isDoubtful() {
		return doubtful;
	}

	public Instant getDeadlineAt() {
		return deadlineAt;
	}

	public String getLastError() {
		return lastError;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	public Long getVersion() {
		return version;
	}

	/** Deliberately omits the payload and the last error. */
	@Override
	public String toString() {
		return "OutboxJob[id=" + id + ", type=" + type + ", aggregateId=" + aggregateId + ", status=" + status
				+ ", attempts=" + attempts + "]";
	}
}
