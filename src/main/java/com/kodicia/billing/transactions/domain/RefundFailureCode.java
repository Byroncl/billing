package com.kodicia.billing.transactions.domain;

/**
 * Why a refund FAILED: a fixed set, never provider text. Each code maps to the {@link ReasonCode} the REFUND_FAILED history
 * event carries.
 */
public enum RefundFailureCode {

	/** The gateway (or the tenant's use of it) has no reversal: the capability or the adapter is missing when the job runs. */
	NOT_SUPPORTED(ReasonCode.REFUND_NOT_SUPPORTED),
	/** The provider's refund window closed (a same-day-only reversal after its cutoff) before the refund could be made. */
	WINDOW_CLOSED(ReasonCode.REFUND_WINDOW_CLOSED),
	/** The provider answered that it will not do it (a client error, a rejected reversal). Final: retrying cannot help. */
	PROVIDER_REJECTED(ReasonCode.REFUND_PROVIDER_REJECTED),
	/** The attempts ran out while the provider could not be reached (timeouts, 5xx, rate limits). */
	PROVIDER_UNREACHABLE(ReasonCode.PROVIDER_UNREACHABLE),
	/** The attempts ran out for any other transient reason (for example the credentials could not be read). */
	ATTEMPTS_EXHAUSTED(ReasonCode.ATTEMPTS_EXHAUSTED);

	private final ReasonCode eventReason;

	RefundFailureCode(ReasonCode eventReason) {
		this.eventReason = eventReason;
	}

	public ReasonCode eventReason() {
		return eventReason;
	}
}
