package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobHandler;
import com.kodicia.billing.transactions.adapter.GatewayFlow;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.adapter.ProviderRateLimitedException;
import com.kodicia.billing.transactions.domain.PaymentLinkUnavailableException;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionNotFoundException;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Creates the payment link of a QUEUED transaction at its slot of the link creation queue (job type INITIATE_LINK, scheduled
 * at the slot when the pay stored the transaction QUEUED). Generic: it resolves the adapter of the transaction's gateway and
 * calls the very same {@link LinkInitiator} the synchronous pay uses, so the failure handling is identical (FAILED, event
 * LINK_FAILED, reason LINK_CREATION_FAILED, the {@code transaction.failed} webhook once, the VERIFY job withdrawn); only the
 * source of the events differs (WORKER). On success the link is stored (its TTL starts now, not at pay time) and the
 * transaction moves QUEUED to AWAITING_PAYMENT (LINK_CREATED).
 *
 * <p><b>Provider rate limit (HTTP 429 and the like).</b> Transient, never a failure: the transaction STAYS QUEUED and gets a new
 * slot from the gateway's queue, no earlier than 30 s (then 60 s, 120 s, 240 s, at most 5 minutes: {@link LinkBackoff}) from now, which
 * is also the job's next attempt; the widget estimate follows the new slot and later pays queue behind it. The step comes from the
 * job's attempts (plus the rate limits that happened before it first ran, remembered in its payload by a synchronous pay that was
 * queued). The retries are bounded only by the job's deadline (counted from the original slot), which finalizes a still queued
 * transaction through the shared deadline rule.
 *
 * <p>Idempotent and crash-safe: it acts only on a transaction that is still QUEUED and has no link; a transaction already
 * linked, settled or failed finishes the job without calling the provider, so a replay (a restart, a stale-lock recovery) never
 * creates a second link. The stored client reference is reused for every call. A job that dies between the provider call and
 * recording the link is retried with the same reference; the provider then refuses the duplicate and the transaction fails like any
 * link failure (the same exposure the synchronous path has between its commit and the call). The job is bounded by the deadline
 * set at pay time: if it is still unfinished then, the transaction is failed through the shared deadline rule ({@link #onExhausted}).
 * Runs outside any database transaction.
 */
@Component
public class LinkInitiationJobHandler implements OutboxJobHandler {

	public static final String TYPE = "INITIATE_LINK";
	/** The fixed reason stored in the job when the provider rate limited the link request. */
	public static final String RATE_LIMITED_REASON = "Provider rate limited the link request";
	/** Payload key: how many rate limits already happened before the job first ran (the synchronous pay that was queued). */
	public static final String RATE_LIMITED_BEFORE = "rateLimitedBefore";

	private final TransactionRepository transactions;
	private final GatewayResolver gateways;
	private final PaymentGatewayRegistry registry;
	private final LinkInitiator initiator;
	private final LinkQueue queue;
	private final PaymentService payments;
	private final Clock clock;

	public LinkInitiationJobHandler(TransactionRepository transactions, GatewayResolver gateways,
			PaymentGatewayRegistry registry, LinkInitiator initiator, LinkQueue queue, PaymentService payments, Clock clock) {
		this.queue = queue;
		this.transactions = transactions;
		this.gateways = gateways;
		this.registry = registry;
		this.initiator = initiator;
		this.payments = payments;
		this.clock = clock;
	}

	@Override
	public String type() {
		return TYPE;
	}

	@Override
	public JobOutcome handle(OutboxJob job) {
		Transaction transaction = transactions.findById(job.getAggregateId()).orElse(null);
		if (transaction == null) {
			return JobOutcome.skipped();
		}
		if (transaction.getStatus() != TransactionStatus.QUEUED || transaction.getPaymentUrl() != null) {
			// Already linked, settled or failed (a replay, or the deadline got there first): nothing left to do.
			return JobOutcome.done();
		}
		Instant slot = transaction.getLinkSlotAt();
		Instant now = clock.instant();
		if (slot != null && now.isBefore(slot)) {
			// Claimed a moment early (clock skew between instances): wait for the slot, never create the link before it.
			return JobOutcome.retry("Waiting for the link slot", Duration.between(now, slot));
		}
		TenantGateway gateway = gateways.byIds(Set.of(transaction.getTenantGatewayId()))
				.get(transaction.getTenantGatewayId());
		if (gateway == null) {
			return JobOutcome.skipped();
		}
		Optional<PaymentGatewayAdapter> adapter = registry.find(gateway.getGateway().getCode())
				.filter(a -> a.flow() == GatewayFlow.LINK);
		if (adapter.isEmpty()) {
			return JobOutcome.skipped();
		}
		try {
			initiator.initiate(transaction, gateway, adapter.get(), Source.WORKER);
		}
		catch (PaymentLinkUnavailableException e) {
			// The transaction is FAILED and its webhook queued by the initiator: the job is done.
		}
		catch (ProviderRateLimitedException e) {
			// The provider rate limited the request: transient. The transaction stays QUEUED, takes a new slot after an exponential
			// backoff (30 s, 60 s, ... at most 5 minutes) and the job comes back then; the job's deadline, counted from the original
			// slot, still ends the retries through the shared deadline rule (onExhausted).
			int step = job.getAttempts() + rateLimitsBefore(job);
			Instant slotAfter = queue.rescheduleAfterRateLimit(transaction.getTenantGatewayId(), transaction.getId(),
					adapter.get().rateLimits(), now, LinkBackoff.afterRateLimit(step));
			return JobOutcome.retry(RATE_LIMITED_REASON, Duration.between(now, slotAfter));
		}
		return JobOutcome.done();
	}

	/** The rate limits that happened before the job first ran (a synchronous pay that was queued after one). */
	private static int rateLimitsBefore(OutboxJob job) {
		Object value = job.getPayload() == null ? null : job.getPayload().get(RATE_LIMITED_BEFORE);
		return value instanceof Number n ? Math.max(n.intValue(), 0) : 0;
	}

	/** The job's deadline passed with the transaction still QUEUED: finalized by the shared deadline rule (source SYSTEM). */
	@Override
	public void onExhausted(OutboxJob job) {
		try {
			payments.expireIfInFlight(job.getAggregateId(), Source.SYSTEM);
		}
		catch (TransactionNotFoundException e) {
			// Nothing to fail.
		}
	}
}
