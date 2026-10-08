package com.kodicia.billing.transactions.domain;

import java.time.Duration;

/**
 * The link creation queue of the payment provider account is too long: the wait a new payment would have exceeds the
 * maximum the provider declares. Thrown by the pay BEFORE anything is created (the pay's database transaction rolls back, so
 * no transaction, event, job or slot exists) and the checkout session stays open, so the customer can retry. Answered as 503
 * with the fixed {@link #MESSAGE} and a {@code Retry-After} of {@link #retryAfterSeconds()}.
 */
public class ProviderBusyException extends RuntimeException {

	/** The one fixed sentence of the answer: no provider name, no numbers. */
	public static final String MESSAGE = "The payment provider is busy. Please retry in a few seconds.";

	/**
	 * The most a customer is ever told to wait before retrying. The queue drains continuously (a slot frees every few seconds),
	 * so a retry well before the full wait may already be accepted; a minute keeps the hint useful for a customer in front of
	 * a payment screen.
	 */
	public static final long MAX_RETRY_AFTER_SECONDS = 60;

	private final Duration wait;

	public ProviderBusyException(Duration wait) {
		super(MESSAGE);
		this.wait = wait;
	}

	/** The wait the refused payment would have had. */
	public Duration getWait() {
		return wait;
	}

	/** The wait rounded UP to whole seconds, at least 1 and at most {@link #MAX_RETRY_AFTER_SECONDS}. */
	public long retryAfterSeconds() {
		long seconds = wait.isNegative() ? 0 : wait.toSeconds() + (wait.getNano() > 0 ? 1 : 0);
		return Math.min(Math.max(seconds, 1), MAX_RETRY_AFTER_SECONDS);
	}
}
