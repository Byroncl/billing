package com.kodicia.billing.transactions.adapter;

/**
 * Outcome of {@link PaymentGatewayAdapter#reverse}, provider-neutral and deliberately free of provider text (a message could
 * carry secrets). An explicit result is FINAL. An adapter signals "outcome unknown or temporary failure" (a timeout, a 5xx, a
 * rate limit) by THROWING, never by returning: the refund job then retries with its backoff, exactly like a charge.
 */
public record ReversalResult(Outcome outcome) {

	public enum Outcome {
		/** The provider reversed the payment (for the amount asked). */
		COMPLETED,
		/** The provider refused for good (a client error, an invalid reference, a closed window on its side). Never retried. */
		REJECTED,
		/** This adapter cannot reverse this payment (the port default, or a payment without the reference the provider needs). */
		NOT_SUPPORTED
	}

	public static ReversalResult completed() {
		return new ReversalResult(Outcome.COMPLETED);
	}

	public static ReversalResult rejected() {
		return new ReversalResult(Outcome.REJECTED);
	}

	public static ReversalResult notSupported() {
		return new ReversalResult(Outcome.NOT_SUPPORTED);
	}
}
