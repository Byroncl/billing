package com.kodicia.billing.outbox;

import java.time.Duration;

/**
 * What a handler decided about a job: finished ({@link Kind#DONE}), deliberately not processed
 * ({@link Kind#SKIPPED}) or to be retried later ({@link Kind#RETRY}). The retry reason is stored in the job's
 * {@code last_error}: it must never contain credentials, tokens or other secrets. A retry may carry an explicit
 * {@code delay} (null = the default backoff schedule). A {@code deferral} is a retry that is NOT a failed attempt (see
 * {@link #defer}).
 */
public record JobOutcome(Kind kind, String reason, Duration delay, boolean deferral) {

	public enum Kind {
		DONE, SKIPPED, RETRY
	}

	public JobOutcome(Kind kind, String reason, Duration delay) {
		this(kind, reason, delay, false);
	}

	public JobOutcome(Kind kind, String reason) {
		this(kind, reason, null, false);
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
		requirePositive(delay);
		return new JobOutcome(Kind.RETRY, reason, delay);
	}

	/**
	 * Wait {@code delay} and try again WITHOUT counting a failed attempt: the job's attempts counter (and so any schedule that
	 * depends on it) and its deadline stay as they are, only its next attempt moves. For waits that are not failures (for example
	 * a provider status-query budget that is used up). The deadline still ends the job; a job without a deadline counts the
	 * deferral as a failed attempt, so nothing can be deferred forever.
	 */
	public static JobOutcome defer(String reason, Duration delay) {
		requirePositive(delay);
		return new JobOutcome(Kind.RETRY, reason, delay, true);
	}

	private static void requirePositive(Duration delay) {
		if (delay == null || delay.isZero() || delay.isNegative()) {
			throw new IllegalArgumentException("The retry delay must be positive");
		}
	}
}
