package com.kodicia.billing.transactions.domain;

/** Unknown session, or one that belongs to another tenant (HTTP 404). */
public class CheckoutSessionNotFoundException extends RuntimeException {

	public CheckoutSessionNotFoundException() {
		super("Checkout session not found");
	}
}
