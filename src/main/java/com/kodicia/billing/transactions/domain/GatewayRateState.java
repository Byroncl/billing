package com.kodicia.billing.transactions.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * The scheduling state of ONE tenant gateway (one set of provider credentials, so one provider budget), created lazily by
 * the first payment that needs a slot. Always read and changed under a short pessimistic row lock
 * ({@code GatewayRateStateLock}), with the TENANT lock taken first.
 *
 * <p><b>Slots (link creation queue).</b> {@link #getNextLinkSlot()} is the next free instant a payment link may be created.
 * A payment takes {@code slot = max(now, next_link_slot)} ({@link #nextSlot}) and moves the free slot one
 * {@link #spacing spacing} past it ({@link #advance}), so link creations are spread at most {@code linksPerMinute} per minute
 * and served strictly in the order the payments reserved them. All instants are whole microseconds (what the database
 * keeps), so what is stored is exactly what was computed.
 *
 * <p>The status-query token bucket ({@code status_tokens}, {@code status_refilled_at}) lives in the same row; it is filled
 * and spent by the status-query budget ({@code StatusBudget}), not by the link queue. Both are changed under the same row lock,
 * never both in one request: the pay takes a slot, a status query takes a token.
 */
@Entity
@Table(name = "gateway_rate_state")
public class GatewayRateState {

	private static final long MICROS_PER_MINUTE = 60_000_000L;

	@Id
	@Column(name = "tenant_gateway_id")
	private Long tenantGatewayId;

	@Column(name = "next_link_slot")
	private Instant nextLinkSlot;

	@Column(name = "status_tokens", precision = 12, scale = 4)
	private BigDecimal statusTokens;

	@Column(name = "status_refilled_at")
	private Instant statusRefilledAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected GatewayRateState() {
	}

	/** A state with nothing reserved (the lazily created row is inserted by the lock, not through this factory). */
	public static GatewayRateState create(Long tenantGatewayId) {
		GatewayRateState s = new GatewayRateState();
		s.tenantGatewayId = tenantGatewayId;
		return s;
	}

	/**
	 * The distance between two consecutive slots for a budget of {@code linksPerMinute}: one minute divided by the budget,
	 * ROUNDED UP to the microsecond. Rounding up (never down) means {@code linksPerMinute} spacings always add up to at least
	 * a minute, so no 60-second window can ever hold more slots than the budget; the cost is under a microsecond per slot.
	 *
	 * @throws IllegalArgumentException when the budget is not positive (0 = unlimited has no spacing: no queue is used)
	 */
	public static Duration spacing(int linksPerMinute) {
		if (linksPerMinute <= 0) {
			throw new IllegalArgumentException("A queue needs a positive links-per-minute budget");
		}
		return Duration.of(Math.ceilDiv(MICROS_PER_MINUTE, (long) linksPerMinute), ChronoUnit.MICROS);
	}

	/**
	 * The slot a payment arriving at {@code now} would get: the later of {@code now} (rounded UP to the microsecond, so the
	 * slot is never before now) and the next free slot. Does not reserve anything.
	 */
	public Instant nextSlot(Instant now) {
		Instant start = ceilToMicros(now);
		return nextLinkSlot != null && nextLinkSlot.isAfter(start) ? nextLinkSlot : start;
	}

	/** Reserves {@code slot} (a value from {@link #nextSlot}): the next free slot becomes one {@code spacing} later. */
	public void advance(Instant slot, Duration spacing) {
		this.nextLinkSlot = slot.plus(spacing);
	}

	/** {@code t} rounded UP to a whole microsecond (what the database keeps), so a stored instant is never before it. */
	public static Instant ceilToMicros(Instant t) {
		Instant floor = t.truncatedTo(ChronoUnit.MICROS);
		return floor.equals(t) ? t : floor.plus(1, ChronoUnit.MICROS);
	}

	/**
	 * The status-query bucket as of {@code now}: refilled for the time since it was last stored, or a FULL one when the gateway
	 * never used it (the row is created by the link queue with no bucket). Does not change the row: store the result with
	 * {@link #storeStatusBucket} once the caller has decided what to do with it.
	 */
	public StatusBucket statusBucket(int perMinute, Instant now) {
		if (statusTokens == null || statusRefilledAt == null) {
			return StatusBucket.full(perMinute, now);
		}
		return StatusBucket.of(statusTokens, statusRefilledAt).refill(perMinute, now);
	}

	/** Stores the bucket (tokens with their 4 decimals, and the instant refill is accounted up to). */
	public void storeStatusBucket(StatusBucket bucket) {
		this.statusTokens = bucket.tokens();
		this.statusRefilledAt = bucket.refilledAt();
	}

	public Long getTenantGatewayId() {
		return tenantGatewayId;
	}

	public Instant getNextLinkSlot() {
		return nextLinkSlot;
	}

	public BigDecimal getStatusTokens() {
		return statusTokens;
	}

	public Instant getStatusRefilledAt() {
		return statusRefilledAt;
	}

	public Long getVersion() {
		return version;
	}
}
