package com.kodicia.billing.transactions.dto;

/** What a link-based payment is doing from the customer's point of view (additive to the payment status). */
public enum PaymentPhase {

	/** Waiting for a slot to create the payment link. */
	QUEUED,
	/** The payment link is ready: the customer can pay. */
	AWAITING_PAYMENT
}
