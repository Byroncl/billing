package com.kodicia.billing.transactions.domain;

/**
 * What a deadline does to an in-flight link transaction: the ONE decision shared by every path that finalizes a link
 * transaction because time ran out (the VERIFY handler's own deadline and the outbox deadline safety net).
 *
 * <ul>
 * <li>The link WAS created (the customer could pay) and went unpaid: {@link EventType#EXPIRED}, reason
 * {@link ReasonCode#LINK_TTL_ELAPSED}, final status EXPIRED.</li>
 * <li>The link was NEVER created (a crash between the database commit and the provider initiation): a technical failure,
 * {@link EventType#LINK_FAILED}, reason {@link ReasonCode#LINK_CREATION_FAILED}, final status FAILED, exactly like an
 * immediate link-creation failure.</li>
 * </ul>
 */
public record DeadlineOutcome(EventType eventType, ReasonCode reasonCode) {

	private static final DeadlineOutcome LINK_UNPAID = new DeadlineOutcome(EventType.EXPIRED,
			ReasonCode.LINK_TTL_ELAPSED);
	private static final DeadlineOutcome LINK_NEVER_CREATED = new DeadlineOutcome(EventType.LINK_FAILED,
			ReasonCode.LINK_CREATION_FAILED);

	/** The outcome of a deadline hit; {@code linkCreated} says whether the customer was ever given a payment link. */
	public static DeadlineOutcome forLink(boolean linkCreated) {
		return linkCreated ? LINK_UNPAID : LINK_NEVER_CREATED;
	}

	/**
	 * What reaching the deadline does to {@code transaction} now. Its link was created when it has a stored payment URL or
	 * it reached AWAITING_PAYMENT (the only way there stores the link); a PENDING or QUEUED transaction without a URL never
	 * had one.
	 */
	public static DeadlineOutcome of(Transaction transaction) {
		return forLink(transaction.getPaymentUrl() != null
				|| transaction.getStatus() == TransactionStatus.AWAITING_PAYMENT);
	}

	/** The final status the deadline leads to. */
	public TransactionStatus finalStatus() {
		return eventType.toStatus();
	}
}
