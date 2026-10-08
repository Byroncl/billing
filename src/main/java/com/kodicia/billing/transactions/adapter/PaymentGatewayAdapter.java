package com.kodicia.billing.transactions.adapter;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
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
	 * What this provider can do: the SOURCE OF TRUTH of the capability document that is mirrored into the catalog at
	 * startup, offered to merchants and checked by the {@code CapabilityGuard}. Declare only what the code really
	 * implements. The default is derived from {@link #flow()} ({@link GatewayFlow#SERVER_CHARGE} to DIRECT_CHARGE,
	 * {@link GatewayFlow#LINK} to LINK_PAYMENT) plus STATUS_QUERY when this adapter overrides {@link #queryStatus}, in
	 * USD with no amount limits; override it to declare more (limits, bank catalog, reversal, other currencies, ...).
	 */
	default GatewayCapabilities capabilities() {
		GatewayCapabilities.Builder builder = GatewayCapabilities.builder().currencies("USD")
				.support(flow() == GatewayFlow.LINK ? Capability.LINK_PAYMENT : Capability.DIRECT_CHARGE);
		if (overridesQueryStatus()) {
			builder.support(Capability.STATUS_QUERY);
		}
		return builder.build();
	}

	private boolean overridesQueryStatus() {
		try {
			return getClass().getMethod("queryStatus", ChargeQuery.class).getDeclaringClass() != PaymentGatewayAdapter.class;
		}
		catch (NoSuchMethodException e) {
			return false;
		}
	}

	/**
	 * The limits of this provider's API, read by the shared code: the on-demand check interval and, for LINK adapters, the
	 * link creation queue (the {@code linksPerMinute} budget spaces link creations; a wait over {@code maxQueueWait} is refused;
	 * 0 = unlimited keeps the immediate link creation and no queue at all). {@code statusQueriesPerMinute} is the status-query
	 * budget: every {@link #queryStatus} the shared code makes for a LINK transaction (the VERIFY job and the on-demand check of the
	 * result endpoint) first takes a token of a per-gateway bucket refilled at that rate (burst: 5 or the budget when smaller); with
	 * none the on-demand check is skipped and the VERIFY job is deferred (0 = unlimited: no bucket, nothing touched). DERIVED from {@link #capabilities()} (LINK_PAYMENT {@code linksPerMinute}, STATUS_QUERY {@code maxPerMinute};
	 * 0 = unlimited) with the default 3 s on-demand interval and the default queue wait, which are not part of the
	 * document: override this method to change them.
	 */
	default GatewayRateLimits rateLimits() {
		return GatewayRateLimits.from(capabilities(), GatewayRateLimits.DEFAULT_ON_DEMAND_INTERVAL);
	}

	/**
	 * Whether {@code failure}, thrown by this adapter's {@link #initiate} or {@link #queryStatus}, means the provider rate limited
	 * us (for example HTTP 429). The shared code treats such a failure as TRANSIENT, never as a result and never as a reason to
	 * fail a transaction: link creation backs off (the transaction stays QUEUED), a status query is retried later. The default
	 * recognizes {@link ProviderRateLimitedException}; an adapter with its own exception type overrides this to classify it.
	 */
	default boolean isRateLimited(RuntimeException failure) {
		return failure instanceof ProviderRateLimitedException;
	}

	/**
	 * Reverses (refunds) an approved payment. Only ever called when the tenant gateway's EFFECTIVE capabilities include
	 * {@code REVERSAL} (the central {@code CapabilityGuard}, checked when the refund is requested and again when its job runs), so
	 * an adapter that declares REVERSAL in {@link #capabilities()} must override this. The shared code enforces the declared
	 * parameters itself (partial amounts, same-day cutoff) BEFORE calling, so an adapter only talks to its provider. Called by the
	 * outbox worker, never inside a database transaction, with the tenant's own credentials.
	 *
	 * <p>Return {@link ReversalResult#completed()} or {@link ReversalResult#rejected()} for an explicit, FINAL answer. Throwing means
	 * "outcome unknown or temporary failure" (timeout, 5xx, rate limit): the refund job retries with backoff. The default is
	 * {@link ReversalResult#notSupported()}.
	 */
	default ReversalResult reverse(ReversalRequest request) {
		return ReversalResult.notSupported();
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
