package com.kodicia.billing.outbox;

import java.time.Duration;
import java.util.List;

/** Retry delays indexed by the number of failed attempts; the last value repeats. */
public final class OutboxBackoff {

	private static final List<Duration> DEFAULT = List.of(Duration.ofSeconds(5), Duration.ofSeconds(30),
			Duration.ofMinutes(2), Duration.ofMinutes(10), Duration.ofHours(1), Duration.ofHours(3),
			Duration.ofHours(6), Duration.ofHours(12));

	private final List<Duration> delays;

	public OutboxBackoff(List<Duration> delays) {
		if (delays == null || delays.isEmpty()) {
			throw new IllegalArgumentException("The backoff schedule needs at least one delay");
		}
		this.delays = List.copyOf(delays);
	}

	public static OutboxBackoff defaults() {
		return new OutboxBackoff(DEFAULT);
	}

	/** Delay before the next attempt once {@code failedAttempts} (1-based) attempts have failed. */
	public Duration delayFor(int failedAttempts) {
		if (failedAttempts < 1) {
			throw new IllegalArgumentException("failedAttempts must be at least 1");
		}
		return delays.get(Math.min(failedAttempts, delays.size()) - 1);
	}
}
