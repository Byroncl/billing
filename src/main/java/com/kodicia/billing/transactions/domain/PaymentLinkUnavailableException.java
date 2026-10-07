package com.kodicia.billing.transactions.domain;

/** The payment link could not be created (provider error, timeout or unsafe URL); the transaction was failed. */
public class PaymentLinkUnavailableException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public static final String MESSAGE = "The payment provider could not create the payment link.";

	public PaymentLinkUnavailableException() {
		super(MESSAGE, null, false, false);
	}
}
