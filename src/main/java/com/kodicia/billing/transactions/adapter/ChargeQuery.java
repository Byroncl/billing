package com.kodicia.billing.transactions.adapter;

/**
 * Asks a gateway what happened to a charge identified by its {@code idempotencyKey}. {@code credentials} is the
 * decrypted gateway credentials; it is excluded from {@link #toString()} and must never be logged.
 */
public record ChargeQuery(String idempotencyKey, String credentials) {

	@Override
	public String toString() {
		return "ChargeQuery[idempotencyKey=" + idempotencyKey + "]";
	}
}
