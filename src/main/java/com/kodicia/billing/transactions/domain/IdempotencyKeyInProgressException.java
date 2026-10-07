package com.kodicia.billing.transactions.domain;

/** Another request with the same Idempotency-Key is still being processed (HTTP 409); retrying later is safe. */
public class IdempotencyKeyInProgressException extends RuntimeException {

	public IdempotencyKeyInProgressException() {
		super("A request with this Idempotency-Key is still being processed; retry shortly");
	}
}
