package com.kodicia.billing.transactions.adapter;

import java.time.Duration;
import java.util.Optional;

/**
 * Hexagonal port to a real payment gateway. Implementations are registered as Spring beans and resolved by
 * {@link #code()}; with none registered for a gateway code the charge job is skipped and the transaction stays
 * PENDING. Implementations must not log the request credentials. Adapters are only ever called from the outbox
 * worker, never inside a database transaction.
 */
public interface PaymentGatewayAdapter {

	/** Width of {@code transactions.gateway_client_ref}: the longest client reference an adapter may declare. */
	int MAX_CLIENT_REFERENCE_LENGTH = 15;

	/** Length used for a LINK adapter that declares none. */
	int DEFAULT_CLIENT_REFERENCE_LENGTH = 14;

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

	/** The collection flow of this gateway; {@link GatewayFlow#SERVER_CHARGE} (today's behaviour) unless overridden. */
	default GatewayFlow flow() {
		return GatewayFlow.SERVER_CHARGE;
	}

	/**
	 * LINK adapters only: the EXACT number of characters of the short client reference the shared code generates for
	 * each payment of this gateway (random uppercase base32, stored in the transaction and sent through
	 * {@link InitiationRequest#clientRef()}). Use it when the provider's own limit is smaller than our 36-char public
	 * ids: declare the length that fits, e.g. 14 for a 15-char limit, at most {@link #MAX_CLIENT_REFERENCE_LENGTH} (the
	 * width of the stored column). 0 (the default) means the gateway needs no short reference: none is generated for a
	 * SERVER_CHARGE gateway, and a LINK gateway (which is always located through its reference) gets
	 * {@link #DEFAULT_CLIENT_REFERENCE_LENGTH}.
	 */
	default int clientReferenceLength() {
		return 0;
	}

	/**
	 * The limits of this provider's API, read by the shared code (today only the on-demand check interval is applied;
	 * the per-minute counters are declared for the rate-limit queue). Unlimited with a 3 s interval by default.
	 */
	default GatewayRateLimits rateLimits() {
		return GatewayRateLimits.UNLIMITED;
	}

	/** How long a link created by {@link #initiate} stays valid (LINK adapters only). */
	default Duration linkTtl() {
		return Duration.ofHours(1);
	}

	/**
	 * LINK adapters only: creates the payment link, called AFTER the pay transaction committed and outside any
	 * database transaction. Throwing means the link could not be created (the transaction is then failed).
	 * For LINK adapters {@link #queryStatus} is called with the transaction's gateway client ref (see
	 * {@link InitiationRequest#clientRef()}) as {@link ChargeQuery#idempotencyKey()}: an empty result means "keep
	 * waiting", a thrown exception a transient failure, and neither ever settles the transaction by itself.
	 */
	default InitiationResult initiate(InitiationRequest request) {
		throw new UnsupportedOperationException("This gateway does not create payment links");
	}
}
