package com.kodicia.billing.transactions.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * The status-query token bucket of ONE tenant gateway, as an immutable value (the arithmetic only; the row and its lock are
 * {@link GatewayRateState} and the service around it).
 *
 * <p><b>Units.</b> Tokens are kept as whole units of 1/10 000 token, exactly the {@code NUMERIC(12,4)} of
 * {@code status_tokens}, so what is stored is what was computed. Time is whole microseconds (what the database keeps). A budget of
 * {@code perMinute} queries refills {@code perMinute / 6000} units per microsecond.
 *
 * <p><b>Refill.</b> Continuous: {@link #refill} adds the units the elapsed time earned (rounded DOWN, never in the caller's
 * favour) and moves {@code refilledAt} forward only by the time those units took (rounded UP), so the fraction of a unit that has
 * not been earned yet is kept and reading the bucket very often loses nothing. A full bucket stores no time: idle minutes never
 * add up beyond the capacity.
 *
 * <p><b>Burst.</b> The capacity is {@link #capacity}: {@link #BURST} (5) tokens, or the whole budget when it is smaller. A small
 * burst lets the first checks of a few payments that arrive together run at once; with the default budget of 25 per minute any
 * 60-second window then holds at most 5 + 25 = 30 queries, which is Payphone's own documented allowance. It is a generic
 * constant of the shared code, not a provider property.
 *
 * <p><b>Debt.</b> The token count may be negative: a negative count is tokens promised to jobs that were told to come back later
 * ({@link #withdraw} on a bucket without tokens), which is how denied jobs get distinct, ordered delays. The service bounds the
 * debt; {@link #waitForToken} is the time a new taker must wait for its own token behind everything already promised.
 */
public final class StatusBucket {

	/** The burst capacity: how many queries may run at once on a full bucket (smaller budgets cap it lower). */
	public static final int BURST = 5;

	static final long UNITS_PER_TOKEN = 10_000L;
	/** {@code units = elapsedMicros * perMinute / MICROS_PER_UNIT_MINUTE}: 60 000 000 micros per minute over 10 000 units per token. */
	private static final long MICROS_PER_UNIT_MINUTE = 6_000L;
	/** After this long idle any bucket is full (even the slowest budget refills its burst in far less). */
	private static final long FULL_AFTER_MICROS = ChronoUnit.DAYS.getDuration().toNanos() / 1_000;

	private final long units;
	private final Instant refilledAt;

	private StatusBucket(long units, Instant refilledAt) {
		this.units = units;
		this.refilledAt = refilledAt;
	}

	/** The capacity in whole tokens for a budget of {@code perMinute}: the burst, or the budget when it is smaller. */
	public static int capacity(int perMinute) {
		return Math.min(BURST, perMinute);
	}

	/** A bucket at capacity as of {@code now} (a gateway's first use). */
	public static StatusBucket full(int perMinute, Instant now) {
		requireBudget(perMinute);
		return new StatusBucket(capacity(perMinute) * UNITS_PER_TOKEN, now.truncatedTo(ChronoUnit.MICROS));
	}

	/** The bucket stored as {@code tokens} (at most 4 decimals are kept, rounded down) as of {@code refilledAt}. */
	public static StatusBucket of(BigDecimal tokens, Instant refilledAt) {
		long units = tokens.movePointRight(4).setScale(0, RoundingMode.FLOOR).longValueExact();
		return new StatusBucket(units, refilledAt.truncatedTo(ChronoUnit.MICROS));
	}

	/** The tokens held (negative = debt), with the 4 decimals that are stored. */
	public BigDecimal tokens() {
		return BigDecimal.valueOf(units, 4);
	}

	/** The instant up to which refill has been accounted for. */
	public Instant refilledAt() {
		return refilledAt;
	}

	/** The bucket as of {@code now}: refilled for the time since {@link #refilledAt()}, never above the capacity. */
	public StatusBucket refill(int perMinute, Instant now) {
		requireBudget(perMinute);
		long cap = capacity(perMinute) * UNITS_PER_TOKEN;
		StatusBucket clamped = units > cap ? new StatusBucket(cap, refilledAt) : this;
		Instant at = now.truncatedTo(ChronoUnit.MICROS);
		long elapsed = ChronoUnit.MICROS.between(refilledAt, at);
		if (elapsed <= 0) {
			return clamped;
		}
		if (clamped.units >= cap || elapsed >= FULL_AFTER_MICROS) {
			return new StatusBucket(cap, at);
		}
		long added = elapsed * perMinute / MICROS_PER_UNIT_MINUTE;
		if (added == 0) {
			return clamped;
		}
		long refilled = clamped.units + added;
		if (refilled >= cap) {
			return new StatusBucket(cap, at);
		}
		long usedMicros = Math.ceilDiv(added * MICROS_PER_UNIT_MINUTE, (long) perMinute);
		return new StatusBucket(refilled, refilledAt.plus(usedMicros, ChronoUnit.MICROS));
	}

	/** Whether a whole token is available (not merely promised). */
	public boolean hasToken() {
		return units >= UNITS_PER_TOKEN;
	}

	/** One token less: it may take the bucket below zero (a promise of a future token). */
	public StatusBucket withdraw() {
		return new StatusBucket(units - UNITS_PER_TOKEN, refilledAt);
	}

	/**
	 * How long until a taker that arrives now has a token of its own: zero when one is available, otherwise the time the missing
	 * units (the debt owed to earlier takers plus the token wanted) take to refill, rounded UP to the microsecond so it is never early.
	 */
	public Duration waitForToken(int perMinute) {
		requireBudget(perMinute);
		if (hasToken()) {
			return Duration.ZERO;
		}
		long missing = UNITS_PER_TOKEN - units;
		return Duration.of(Math.ceilDiv(missing * MICROS_PER_UNIT_MINUTE, (long) perMinute), ChronoUnit.MICROS);
	}

	/**
	 * The bucket after the provider itself rate limited us: in debt of {@code penalty} worth of refill as of {@code now} (so the
	 * next takers wait at least that long), unless it already owes more.
	 */
	public StatusBucket penalized(int perMinute, Instant now, Duration penalty) {
		requireBudget(perMinute);
		long debt = perMinute * penalty.toMillis() / 6;
		long target = -debt;
		return units > target ? new StatusBucket(target, now.truncatedTo(ChronoUnit.MICROS)) : this;
	}

	private static void requireBudget(int perMinute) {
		if (perMinute <= 0) {
			throw new IllegalArgumentException("A token bucket needs a positive per-minute budget (0 = unlimited has none)");
		}
	}

	@Override
	public boolean equals(Object o) {
		return o instanceof StatusBucket other && units == other.units && refilledAt.equals(other.refilledAt);
	}

	@Override
	public int hashCode() {
		return Objects.hash(units, refilledAt);
	}

	@Override
	public String toString() {
		return "StatusBucket[tokens=" + tokens() + ", refilledAt=" + refilledAt + "]";
	}
}
