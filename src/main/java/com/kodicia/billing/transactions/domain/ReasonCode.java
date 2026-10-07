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
	PROVIDER_UNREACHABLE
}
