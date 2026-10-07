package com.kodicia.billing.transactions.domain;

/**
 * What happened in one history event. Each type leads to exactly ONE status ({@link #toStatus()}), so the status a
 * transition produces and the event that records it can never disagree: the recorder derives the target status from the
 * type. {@link #LINK_FAILED} and {@link #FAILED} both lead to FAILED: the first is a payment link that could not be created,
 * the second any other technical failure. A deadline hit on a link that was never created is a {@link #LINK_FAILED}.
 */
public enum EventType {

	/** The transaction was created (the only event with no previous status). */
	CREATED(TransactionStatus.PENDING),
	/** Waiting for a slot to create the link (emitted only by the rate-limit queue). */
	LINK_QUEUED(TransactionStatus.QUEUED),
	/** The payment link exists and the customer can pay. */
	LINK_CREATED(TransactionStatus.AWAITING_PAYMENT),
	/** The payment link could not be created. */
	LINK_FAILED(TransactionStatus.FAILED),
	APPROVED(TransactionStatus.APPROVED),
	DECLINED(TransactionStatus.DECLINED),
	CANCELED(TransactionStatus.CANCELED),
	EXPIRED(TransactionStatus.EXPIRED),
	FAILED(TransactionStatus.FAILED);

	private final TransactionStatus toStatus;

	EventType(TransactionStatus toStatus) {
		this.toStatus = toStatus;
	}

	/** The status a transaction has after this event. */
	public TransactionStatus toStatus() {
		return toStatus;
	}

	/** The usual event type for reaching {@code status} (FAILED maps to {@link #FAILED}, not {@link #LINK_FAILED}). */
	public static EventType forStatus(TransactionStatus status) {
		return switch (status) {
			case PENDING -> CREATED;
			case QUEUED -> LINK_QUEUED;
			case AWAITING_PAYMENT -> LINK_CREATED;
			case APPROVED -> APPROVED;
			case DECLINED -> DECLINED;
			case CANCELED -> CANCELED;
			case EXPIRED -> EXPIRED;
			case FAILED -> FAILED;
		};
	}
}
