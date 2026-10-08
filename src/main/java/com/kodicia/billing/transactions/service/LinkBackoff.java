package com.kodicia.billing.transactions.service;

import java.time.Duration;

/**
 * The wait after a provider answers a link creation with "too many requests": 30 s, then doubling (60 s, 120 s, 240 s) and capped
 * at {@link #MAX} (5 minutes). The cap keeps a retry close enough to notice the provider recovering and, with the job's deadline
 * (which ends the retries whatever the step), keeps every wait finite; a transaction stays QUEUED all along.
 */
public final class LinkBackoff {

	/** The first wait. */
	public static final Duration FIRST = Duration.ofSeconds(30);

	/** The longest wait between two attempts. */
	public static final Duration MAX = Duration.ofMinutes(5);

	private LinkBackoff() {
	}

	/** The wait after the rate limit number {@code step} + 1 (step 0 = the first rate limit); a negative step is the first. */
	public static Duration afterRateLimit(int step) {
		int doublings = Math.min(Math.max(step, 0), 20);
		Duration wait = FIRST.multipliedBy(1L << doublings);
		return wait.compareTo(MAX) > 0 ? MAX : wait;
	}
}
