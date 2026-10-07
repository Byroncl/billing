package com.kodicia.billing.transactions.domain;

/** The Idempotency-Key was already used with a different request body (HTTP 422). */
public class IdempotencyKeyReusedException extends RuntimeException {

	public IdempotencyKeyReusedException() {
		super("This Idempotency-Key was already used with a different request body");
	}
}
