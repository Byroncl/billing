package com.kodicia.billing.transactions.domain;

/** The refund amount is not a positive amount with at most 2 decimals (HTTP 422). */
public class InvalidRefundAmountException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public static final String MESSAGE = "The refund amount must be positive with at most 2 decimals.";

	public InvalidRefundAmountException() {
		super(MESSAGE, null, false, false);
	}
}
