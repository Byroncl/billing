package com.kodicia.billing.transactions.adapter;

/**
 * The provider-neutral signal "the provider answered that we are sending too many requests" (for example HTTP 429). Any
 * {@link PaymentGatewayAdapter} may throw it from {@link PaymentGatewayAdapter#initiate} or
 * {@link PaymentGatewayAdapter#queryStatus}; an adapter that prefers its own exception type tells the shared code through
 * {@link PaymentGatewayAdapter#isRateLimited}. It is TRANSIENT everywhere and never finalizes a transaction by itself: link creation
 * backs off and keeps the transaction queued, a status query is retried later. Like every adapter failure it carries a fixed
 * text only: nothing from the provider's answer (body, token, URL) is kept here.
 */
public class ProviderRateLimitedException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	/** The only message this exception ever has. */
	public static final String MESSAGE = "The payment provider rate limited the request";

	public ProviderRateLimitedException() {
		super(MESSAGE, null, false, false);
	}
}
