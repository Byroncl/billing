package com.kodicia.billing.ratelimit;

import java.time.Clock;
import java.time.Instant;

/**
 * A thread-safe token bucket with exact integer arithmetic and an injectable {@link Clock}.
 *
 * <p><b>Units.</b> One token is {@value #UNITS_PER_TOKEN} units (the nanoseconds of a minute). The bucket refills at
 * {@code refillPerMinute} units per elapsed nanosecond, so {@code refillPerMinute} tokens come back in exactly one
 * minute and no fraction of a token is ever lost or invented by rounding: elapsed time is the only input, the stored
 * level is an exact multiple of 1/60e9 token. The level is capped at {@code capacity} tokens (the burst), so a long
 * idle gap never grants more than the burst.
 *
 * <p><b>Boundary.</b> A request needs a full token ({@value #UNITS_PER_TOKEN} units). When exactly one token's worth of
 * time has elapsed since the bucket was empty the next request is granted; one nanosecond less is refused and
 * {@link #tryConsume()} reports exactly that one nanosecond as the wait (waits are rounded UP to the nanosecond).
 *
 * <p>Every operation is {@code synchronized} on the bucket (a few integer operations), so concurrent callers can never
 * be granted more than the capacity plus what the clock refilled.
 */
public final class TokenBucket {

	/** Units of one token: the nanoseconds in a minute. */
	public static final long UNITS_PER_TOKEN = 60_000_000_000L;
	/** Largest accepted capacity and rate: keeps {@code capacity * UNITS_PER_TOKEN} far from overflowing a long. */
	public static final long MAX_VALUE = 1_000_000L;

	private final long capacityUnits;
	private final long refillPerMinute;
	private final long nanosToFill;
	private final Clock clock;

	private long units;
	private long lastRefillNanos;
	private long lastTouchedNanos;

	public TokenBucket(long capacity, long refillPerMinute, Clock clock) {
		if (capacity < 1 || capacity > MAX_VALUE || refillPerMinute < 1 || refillPerMinute > MAX_VALUE) {
			throw new IllegalArgumentException("capacity and refillPerMinute must be between 1 and " + MAX_VALUE);
		}
		this.capacityUnits = capacity * UNITS_PER_TOKEN;
		this.refillPerMinute = refillPerMinute;
		this.nanosToFill = ceilDiv(capacityUnits, refillPerMinute);
		this.clock = clock;
		this.units = capacityUnits;
		long now = nowNanos();
		this.lastRefillNanos = now;
		this.lastTouchedNanos = now;
	}

	/** Takes one token. Returns 0 when it was granted, otherwise the nanoseconds until one token is available (> 0). */
	public synchronized long tryConsume() {
		long now = refill();
		lastTouchedNanos = now;
		if (units >= UNITS_PER_TOKEN) {
			units -= UNITS_PER_TOKEN;
			return 0;
		}
		return waitNanos();
	}

	/** Nanoseconds until a token is available (0 when one is), without consuming. */
	public synchronized long nanosUntilAvailable() {
		refill();
		return units >= UNITS_PER_TOKEN ? 0 : waitNanos();
	}

	/** Gives one token back (never above the capacity): used to undo a consumption of a rejected request. */
	public synchronized void refund() {
		long now = refill();
		lastTouchedNanos = now;
		units = Math.min(capacityUnits, units + UNITS_PER_TOKEN);
	}

	/** True when the bucket is back at its full capacity: it then carries no state and may be forgotten. */
	public synchronized boolean isFull() {
		refill();
		return units == capacityUnits;
	}

	/** Whole tokens available now (never negative). */
	public synchronized long availableTokens() {
		refill();
		return units / UNITS_PER_TOKEN;
	}

	/** The last time (clock nanoseconds) the bucket was consumed from or refunded to: its idleness. */
	synchronized long lastTouchedNanos() {
		return lastTouchedNanos;
	}

	private long waitNanos() {
		return ceilDiv(UNITS_PER_TOKEN - units, refillPerMinute);
	}

	private long refill() {
		long now = nowNanos();
		long elapsed = now - lastRefillNanos;
		if (elapsed < 0) {
			// The clock went backwards: the new moment is the anchor and no time is credited (or taken away).
			lastRefillNanos = now;
			return now;
		}
		if (elapsed > 0) {
			if (units < capacityUnits) {
				// Capped at the time that would fill the whole bucket, so the product cannot overflow.
				units = Math.min(capacityUnits, units + Math.min(elapsed, nanosToFill) * refillPerMinute);
			}
			lastRefillNanos = now;
		}
		return now;
	}

	private long nowNanos() {
		Instant instant = clock.instant();
		try {
			return Math.addExact(Math.multiplyExact(instant.getEpochSecond(), 1_000_000_000L), instant.getNano());
		}
		catch (ArithmeticException e) {
			return instant.getEpochSecond() < 0 ? Long.MIN_VALUE / 2 : Long.MAX_VALUE / 2; // beyond year 2262
		}
	}

	private static long ceilDiv(long numerator, long denominator) {
		return Math.floorDiv(numerator + denominator - 1, denominator);
	}
}
