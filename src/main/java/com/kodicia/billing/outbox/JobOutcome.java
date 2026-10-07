package com.kodicia.billing.outbox;

import java.time.Duration;

/**
 * What a handler decided about a job: finished ({@link Kind#DONE}), deliberately not processed
 * ({@link Kind#SKIPPED}) or to be retried later ({@link Kind#RETRY}). The retry reason is stored in the job's
 * {@code last_error}: it must never contain credentials, tokens or other secrets. A retry may carry an explicit
 * {@code delay} (null = the default backoff schedule).
 */
public record JobOutcome(Kind kind, String reason, Duration delay) {

	public enum Kind {
		DONE, SKIPPED, RETRY
	}

	public JobOutcome(Kind kind, String reason) {
		this(kind, reason, null);
	}

	public static JobOutcome done() {
		return new JobOutcome(Kind.DONE, null);
	}

	public static JobOutcome skipped() {
		return new JobOutcome(Kind.SKIPPED, null);
	}

	public static JobOutcome retry(String reason) {
		return new JobOutcome(Kind.RETRY, reason);
	}

	/** Retry after exactly {@code delay} instead of the default backoff (job-specific schedules, e.g. VERIFY). */
	public static JobOutcome retry(String reason, Duration delay) {
		if (delay == null || delay.isZero() || delay.isNegative()) {
			throw new IllegalArgumentException("The retry delay must be positive");
		}
		return new JobOutcome(Kind.RETRY, reason, delay);
	}
}
