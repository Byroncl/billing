package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A provider NOTIFIED a hint for (tenant gateway, client reference): "this payment may have changed". Generic: it knows no
 * provider and no payload, the provider's own endpoint decodes what it receives and calls this with the gateway the endpoint key
 * identified, the reference and, at most, a short fixed provider code.
 *
 * <p>A notification is NEVER applied. It cannot be authenticated, so all it can do is make the check that was coming anyway happen
 * now: the VERIFY job of the transaction is made due immediately (one job per transaction, created when it is missing), and ONE
 * status-neutral {@code PROVIDER_NOTIFIED} event (source NOTIFICATION) is written. The job then asks the provider, server to server
 * and with the tenant's own credentials, through the status-query budget (an immediately due job still takes a token, or is told when
 * one is promised); only that answer can change the status.
 *
 * <p>Bounds against a flood of forged hints: only a transaction that is AWAITING_PAYMENT is considered (a QUEUED one has no link
 * yet, a final one is done); the atomic {@code last_checked_at} claim the on-demand check of the result endpoint uses lets ONE hint
 * per throttle window (the adapter's on-demand interval) through, so the rest write nothing and move nothing; a job that is
 * already running, or that was promised a budget slot for later, is left alone and records no event. Everything happens in one
 * short database transaction and never calls the provider.
 */
@Service
public class ProviderHints {

	/** What a hint did. */
	public enum Outcome {
		/** No transaction of this gateway has that reference (the answer must not reveal that). */
		UNKNOWN_TRANSACTION,
		/** The transaction is not waiting for a payment (queued, pending without a link, or final): nothing to confirm. */
		NOT_AWAITING_PAYMENT,
		/** A hint of this window already won the claim: nothing was written. */
		THROTTLED,
		/** The window was claimed but the job is running now or waits for a promised budget slot: no event, nothing moved. */
		NOT_SCHEDULED,
		/** The job runs at once and the event was recorded. */
		SCHEDULED
	}

	private final TransactionRepository transactions;
	private final TransactionRecorder recorder;
	private final OutboxService outbox;
	private final PaymentGatewayRegistry registry;
	private final Clock clock;

	public ProviderHints(TransactionRepository transactions, TransactionRecorder recorder, OutboxService outbox,
			PaymentGatewayRegistry registry, Clock clock) {
		this.transactions = transactions;
		this.recorder = recorder;
		this.outbox = outbox;
		this.registry = registry;
		this.clock = clock;
	}

	/**
	 * @param gateway the tenant gateway the provider's endpoint key identified
	 * @param clientReference the reference the provider knows the payment by (never trusted beyond the lookup)
	 * @param providerStatus the provider's fixed short code ("2" or "3" for Payphone) or null; recorded only when it is a short code
	 */
	@Transactional
	public Outcome notified(TenantGateway gateway, String clientReference, String providerStatus) {
		Transaction transaction = transactions.findByTenantGatewayIdAndGatewayClientRef(gateway.getId(), clientReference)
				.orElse(null);
		if (transaction == null) {
			return Outcome.UNKNOWN_TRANSACTION;
		}
		Optional<PaymentGatewayAdapter> adapter = registry.find(gateway.getGateway().getCode());
		if (transaction.getStatus() != TransactionStatus.AWAITING_PAYMENT || adapter.isEmpty()) {
			return Outcome.NOT_AWAITING_PAYMENT;
		}
		Duration interval = adapter.get().rateLimits().onDemandCheckInterval();
		Instant now = clock.instant();
		if (transactions.claimStatusCheck(transaction.getId(), now, now.minus(interval)) != 1) {
			return Outcome.THROTTLED;
		}
		String waitingForToken = LinkPaymentVerifier.Result.BUDGET_RESERVED.reason();
		OutboxService.DueResult due = outbox.makeDueNow(PaymentVerifyJobHandler.TYPE, transaction.getId(),
				PaymentVerifyJobHandler.NOTIFIED_REASON, waitingForToken);
		if (due == OutboxService.DueResult.ABSENT) {
			Instant linkDue = transaction.getLinkSlotAt() != null ? transaction.getLinkSlotAt() : transaction.getCreatedAt();
			outbox.enqueueAt(PaymentVerifyJobHandler.TYPE, transaction.getId(), null, 1, now,
					PaymentVerifyJobHandler.outboxDeadline(linkDue, adapter.get()));
			due = outbox.makeDueNow(PaymentVerifyJobHandler.TYPE, transaction.getId(), PaymentVerifyJobHandler.NOTIFIED_REASON,
					waitingForToken);
		}
		if (due != OutboxService.DueResult.MADE_DUE && due != OutboxService.DueResult.ALREADY_DUE) {
			return Outcome.NOT_SCHEDULED;
		}
		recorder.recordNotified(transaction, Source.NOTIFICATION, providerStatus);
		return Outcome.SCHEDULED;
	}
}
