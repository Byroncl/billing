package com.kodicia.billing.transactions.domain;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The status of a transaction. {@link #PENDING} is the initial state of every transaction (created, being processed with
 * the provider). {@link #QUEUED} waits for a slot to create the link (emitted only by the rate-limit queue).
 * {@link #AWAITING_PAYMENT} means "link ready", NOT "the customer is paying" (providers do not tell when a link is
 * opened). The final states are {@link #APPROVED}, {@link #DECLINED} (bank or gateway rejected), {@link #CANCELED} (the
 * customer canceled), {@link #EXPIRED} (our deadline passed without payment) and {@link #FAILED} (technical error).
 *
 * <p>The transition table lives in ONE place, {@link #canTransitionTo}, and the sets that define "in-flight", "final"
 * and what monthly limits count are constants of this type, used everywhere.
 */
public enum TransactionStatus {
	PENDING, QUEUED, AWAITING_PAYMENT, APPROVED, DECLINED, CANCELED, EXPIRED, FAILED;

	/** Not settled yet: PENDING, QUEUED and AWAITING_PAYMENT. These emit no webhook and are what reports call "pending". */
	public static final Set<TransactionStatus> IN_FLIGHT = Collections
			.unmodifiableSet(EnumSet.of(PENDING, QUEUED, AWAITING_PAYMENT));

	/** Settled for good: every status that is not in flight. A final status never changes. */
	public static final Set<TransactionStatus> FINAL = Collections
			.unmodifiableSet(EnumSet.complementOf(EnumSet.copyOf(IN_FLIGHT)));

	/** What the monthly limits count: in-flight transactions plus the approved ones (the rest frees its quota). */
	public static final Set<TransactionStatus> COUNTED_FOR_LIMITS = Collections
			.unmodifiableSet(EnumSet.of(PENDING, QUEUED, AWAITING_PAYMENT, APPROVED));

	public boolean isFinal() {
		return FINAL.contains(this);
	}

	public boolean isInFlight() {
		return IN_FLIGHT.contains(this);
	}

	/**
	 * The enforced transition table, one row per status: PENDING goes anywhere else; QUEUED to AWAITING_PAYMENT, FAILED or
	 * EXPIRED; AWAITING_PAYMENT to any final status; a final status never changes. Moving to the same status is never a
	 * transition (an idempotent re-application writes nothing).
	 */
	private static final Map<TransactionStatus, Set<TransactionStatus>> ALLOWED = allowed();

	private static Map<TransactionStatus, Set<TransactionStatus>> allowed() {
		Map<TransactionStatus, Set<TransactionStatus>> table = new EnumMap<>(TransactionStatus.class);
		table.put(PENDING, EnumSet.of(QUEUED, AWAITING_PAYMENT, APPROVED, DECLINED, CANCELED, EXPIRED, FAILED));
		table.put(QUEUED, EnumSet.of(AWAITING_PAYMENT, FAILED, EXPIRED));
		table.put(AWAITING_PAYMENT, EnumSet.of(APPROVED, DECLINED, CANCELED, EXPIRED, FAILED));
		for (TransactionStatus status : FINAL) {
			table.put(status, EnumSet.noneOf(TransactionStatus.class));
		}
		return table;
	}

	/** Whether a transaction in this status may move to {@code target} (see the table above). */
	public boolean canTransitionTo(TransactionStatus target) {
		return ALLOWED.get(this).contains(target);
	}
}
