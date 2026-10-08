package com.kodicia.billing.transactions.domain;

/**
 * What happened in one history event. Each type except the status-neutral ones ({@link #PROVIDER_NOTIFIED} and the three refund
 * events, see {@link #isRefund()}) leads to exactly ONE
 * status ({@link #toStatus()}), so the status a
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
	FAILED(TransactionStatus.FAILED),
	/**
	 * The provider told us something about the payment (for Payphone: a notification) and we are going to check it. A STATUS-NEUTRAL
	 * event: it leads to no status ({@link #toStatus()} is null, {@link #changesStatus()} is false), it is never a transition and the
	 * transition table does not know it. Only the recorder writes it, with the status the transaction has at that moment as both its
	 * from and its to status.
	 */
	PROVIDER_NOTIFIED(null),
	/**
	 * A refund of this payment was requested (T35a). STATUS-NEUTRAL like {@link #PROVIDER_NOTIFIED}: a refund never changes the
	 * transaction status (it stays APPROVED), so the event's from and to status are the status the transaction has. Written only
	 * through {@link com.kodicia.billing.transactions.service.TransactionRecorder#recordRefund}, with a refund reason code.
	 */
	REFUND_REQUESTED(null),
	/** The refund was confirmed by the provider and counted in the transaction's refunded amount. Status-neutral. */
	REFUND_COMPLETED(null),
	/** The refund failed (a fixed failure reason code); nothing was refunded. Status-neutral. */
	REFUND_FAILED(null);

	private final TransactionStatus toStatus;

	EventType(TransactionStatus toStatus) {
		this.toStatus = toStatus;
	}

	/** The status a transaction has after this event; null for the status-neutral {@link #PROVIDER_NOTIFIED}. */
	public TransactionStatus toStatus() {
		return toStatus;
	}

	/** False only for the status-neutral {@link #PROVIDER_NOTIFIED}: every other type moves the transaction to {@link #toStatus()}. */
	public boolean changesStatus() {
		return toStatus != null;
	}

	/** True for the three refund events, which describe a refund and never a status change. */
	public boolean isRefund() {
		return this == REFUND_REQUESTED || this == REFUND_COMPLETED || this == REFUND_FAILED;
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
