package com.kodicia.billing.transactions.service;

import com.kodicia.billing.transactions.adapter.GatewayRateLimits;
import com.kodicia.billing.transactions.domain.GatewayRateState;
import com.kodicia.billing.transactions.domain.ProviderBusyException;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.dto.QueueInfo;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The link creation queue of a payment provider account, generic for any adapter that declares a links-per-minute budget
 * through {@link com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter#rateLimits()} (0 = unlimited: no queue, no state
 * row, today's behaviour exactly). Nothing here knows a provider.
 *
 * <p>A payment takes the next slot of its gateway inside the pay's database transaction ({@link #reserve}); a slot at most
 * {@link #IMMEDIATE_THRESHOLD} away means the link is created right away, a later one means the transaction waits QUEUED for its
 * INITIATE_LINK job. A wait over the provider's maximum is refused before anything is created.
 */
@Component
public class LinkQueue {

	/** A slot this close to now is not worth queueing: the link is created immediately, exactly as without a budget. */
	public static final Duration IMMEDIATE_THRESHOLD = Duration.ofSeconds(1);

	/**
	 * The outcome of {@link #reserve}.
	 *
	 * @param slot the reserved slot, or null when the adapter has no budget (nothing reserved)
	 * @param queued whether the link must wait for its slot (more than {@link #IMMEDIATE_THRESHOLD} away)
	 */
	public record Reservation(Instant slot, boolean queued) {

		static final Reservation NONE = new Reservation(null, false);
	}

	private final GatewayRateStateLock stateLock;
	private final TransactionRepository transactions;

	public LinkQueue(GatewayRateStateLock stateLock, TransactionRepository transactions) {
		this.stateLock = stateLock;
		this.transactions = transactions;
	}

	/**
	 * Takes the next slot of the tenant gateway: {@code slot = max(now, next_link_slot)} and the next free slot moves one spacing
	 * (a minute divided by the budget) past it. Must run inside the pay's transaction AFTER the tenant lock. Refuses, BEFORE
	 * reserving anything, a wait over {@link GatewayRateLimits#maxQueueWait()}.
	 *
	 * @throws ProviderBusyException when the wait would exceed the maximum (the caller's transaction rolls back)
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Reservation reserve(Long tenantGatewayId, GatewayRateLimits limits, Instant now) {
		if (limits.linksPerMinute() <= 0) {
			return Reservation.NONE;
		}
		GatewayRateState state = stateLock.acquire(tenantGatewayId);
		Instant slot = state.nextSlot(now);
		Duration wait = Duration.between(now, slot);
		if (wait.compareTo(limits.maxQueueWait()) > 0) {
			throw new ProviderBusyException(wait);
		}
		state.advance(slot, GatewayRateState.spacing(limits.linksPerMinute()));
		return new Reservation(slot, wait.compareTo(IMMEDIATE_THRESHOLD) > 0);
	}

	/**
	 * The provider rate limited a link creation: gives the QUEUED transaction a NEW slot, no earlier than {@code now + backoff}
	 * and never before the gateway's next free slot, and stores it as the transaction's {@code link_slot_at} (so the widget
	 * estimate follows it). The new slot is taken from the gateway's queue like any other: the next free slot moves one spacing
	 * past it, so a payment that arrives later queues BEHIND this retry and link creations stay one spacing apart. An adapter
	 * without a link budget has no queue row: the slot is simply {@code now + backoff}. Runs in its own short transaction (or the
	 * caller's); takes ONLY the gateway row, never the tenant lock. Nothing slow runs while the row is held.
	 *
	 * @return the new slot
	 * @throws org.springframework.dao.PessimisticLockingFailureException when the row cannot be locked within the timeout
	 */
	@Transactional
	public Instant rescheduleAfterRateLimit(Long tenantGatewayId, Long transactionId, GatewayRateLimits limits, Instant now,
			Duration backoff) {
		Instant earliest = now.plus(backoff);
		Instant slot;
		if (limits.linksPerMinute() <= 0) {
			slot = GatewayRateState.ceilToMicros(earliest);
		}
		else {
			GatewayRateState state = stateLock.acquire(tenantGatewayId);
			slot = state.nextSlot(earliest);
			state.advance(slot, GatewayRateState.spacing(limits.linksPerMinute()));
		}
		transactions.updateQueuedLinkSlot(transactionId, slot, TransactionStatus.QUEUED);
		return slot;
	}

	/**
	 * Where a QUEUED transaction stands: position = 1 + the QUEUED transactions of the same gateway with an earlier slot (ties
	 * broken by id), estimated wait = the seconds until its slot rounded up, never negative. ONE count statement, whatever the
	 * length of the queue.
	 */
	public QueueInfo describe(Transaction transaction, Instant now) {
		Instant slot = transaction.getLinkSlotAt();
		if (slot == null) {
			// A QUEUED row without a slot cannot be ordered: it is next, with nothing to wait for.
			return new QueueInfo(1, 0);
		}
		return describe(transaction.getTenantGatewayId(), transaction.getId(), slot, now);
	}

	/** As {@link #describe(Transaction, Instant)} for a transaction known by its ids and its (possibly just changed) slot. */
	public QueueInfo describe(Long tenantGatewayId, Long transactionId, Instant slot, Instant now) {
		long ahead = transactions.countQueuedAhead(tenantGatewayId, TransactionStatus.QUEUED, slot, transactionId);
		Duration left = Duration.between(now, slot);
		long seconds = left.isNegative() ? 0 : left.toSeconds() + (left.getNano() > 0 ? 1 : 0);
		return new QueueInfo(Math.toIntExact(ahead + 1), seconds);
	}
}
