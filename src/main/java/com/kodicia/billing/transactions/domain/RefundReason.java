package com.kodicia.billing.transactions.domain;

/**
 * Why the requester asked for the refund: a small FIXED set chosen by the requester (no free text in v1, a free text could
 * carry personal data). It is recorded in the refund and, as the matching {@link ReasonCode}, in the REFUND_REQUESTED event.
 */
public enum RefundReason {

	CUSTOMER_REQUEST(ReasonCode.REFUND_CUSTOMER_REQUEST),
	DUPLICATE(ReasonCode.REFUND_DUPLICATE),
	FRAUD(ReasonCode.REFUND_FRAUD),
	OTHER(ReasonCode.REFUND_OTHER);

	private final ReasonCode eventReason;

	RefundReason(ReasonCode eventReason) {
		this.eventReason = eventReason;
	}

	/** The reason code the history event of the request carries. */
	public ReasonCode eventReason() {
		return eventReason;
	}
}
