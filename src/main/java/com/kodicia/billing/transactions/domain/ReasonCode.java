package com.kodicia.billing.transactions.domain;

/**
 * Why a transaction changed status: a small FIXED set of codes, never free text (a provider message could carry
 * secrets). An event may have no reason (null) when the type says it all.
 */
public enum ReasonCode {

	/** The provider confirmed the payment. */
	PROVIDER_APPROVED,
	/** The bank or gateway rejected the payment. */
	PROVIDER_DECLINED,
	/** The provider reported the payment as canceled (for Payphone: its "Canceled" status). */
	PROVIDER_CANCELED,
	/** The provider reported a technical failure for the payment. */
	PROVIDER_FAILED,
	/** Our own deadline (link validity plus grace) passed without a payment, for a payment link that WAS created. */
	LINK_TTL_ELAPSED,
	/** The payment link could not be created, or was never created before our own deadline passed. */
	LINK_CREATION_FAILED,
	/** The charge attempts ran out. */
	ATTEMPTS_EXHAUSTED,
	/** The provider could not be reached (reserved for the paths that will give up on an unreachable provider). */
	PROVIDER_UNREACHABLE,

	// ---- refunds: the codes of the refund history events (status-neutral events, see EventType) ----

	/** A refund was requested for a customer request ({@link RefundReason#CUSTOMER_REQUEST}). */
	REFUND_CUSTOMER_REQUEST,
	/** A refund was requested because the payment was made twice ({@link RefundReason#DUPLICATE}). */
	REFUND_DUPLICATE,
	/** A refund was requested because of fraud ({@link RefundReason#FRAUD}). */
	REFUND_FRAUD,
	/** A refund was requested for another reason ({@link RefundReason#OTHER}). */
	REFUND_OTHER,
	/** The provider confirmed the reversal. */
	REFUND_PROVIDER_CONFIRMED,
	/** The refund failed: the gateway has no reversal for this tenant ({@link RefundFailureCode#NOT_SUPPORTED}). */
	REFUND_NOT_SUPPORTED,
	/** The refund failed: the provider's refund window closed ({@link RefundFailureCode#WINDOW_CLOSED}). */
	REFUND_WINDOW_CLOSED,
	/** The refund failed: the provider rejected it ({@link RefundFailureCode#PROVIDER_REJECTED}). */
	REFUND_PROVIDER_REJECTED
}
