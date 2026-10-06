package com.kodicia.billing.transactions.domain;

/** The session is expired or no longer open, e.g. a second payment attempt (HTTP 410). */
public class CheckoutSessionGoneException extends RuntimeException {

	public CheckoutSessionGoneException() {
		super("The checkout session has expired or is no longer open.");
	}
}
