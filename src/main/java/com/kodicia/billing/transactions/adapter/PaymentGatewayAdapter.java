package com.kodicia.billing.transactions.adapter;

import java.util.Optional;

/**
 * Hexagonal port to a real payment gateway. Implementations are registered as Spring beans and resolved by
 * {@link #code()}; with none registered for a gateway code the charge job is skipped and the transaction stays
 * PENDING. Implementations must not log the request credentials. Adapters are only ever called from the outbox
 * worker, never inside a database transaction.
 */
public interface PaymentGatewayAdapter {

	/** Catalog gateway code this adapter handles (e.g. {@code STRIPE}). Must be unique among adapters. */
	String code();

	/**
	 * Charges the request. An explicit APPROVED/DECLINED/FAILED result is final. Throwing (or returning null) means
	 * "outcome unknown": the charge is retried later with the same {@link ChargeRequest#idempotencyKey()}.
	 */
	ChargeResult charge(ChargeRequest request);

	/**
	 * Looks a charge up by idempotency key, used before retrying a doubtful charge so it is never repeated.
	 * Returns empty when the gateway has no such charge or this adapter cannot look charges up (the default).
	 */
	default Optional<ChargeResult> queryStatus(ChargeQuery query) {
		return Optional.empty();
	}
}
