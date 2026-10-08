package com.kodicia.billing.transactions.service;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobHandler;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.adapter.ReversalRequest;
import com.kodicia.billing.transactions.adapter.ReversalResult;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundFailureCode;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.repository.RefundRepository;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * Executes a REQUESTED refund through its gateway adapter (job type {@value #TYPE}). Runs OUTSIDE any database transaction (the
 * worker calls it that way): the provider is called with no transaction open and no row lock held, and every database step is the
 * short transaction of {@link RefundSettlement}, which moves the refund REQUESTED to PROCESSING before the call and settles it
 * COMPLETED or FAILED after it, once, from a non-final state only (so two runs of the same job, for instance after a stale lock
 * recovery, can never apply a result twice).
 *
 * <p>Retries use the outbox rules: a transient failure (the adapter THROWS: timeout, 5xx, rate limit) is retried with the outbox
 * backoff; a job of a same-day provider carries the cutoff of its window as its deadline, so it retries until then and the refund then
 * fails WINDOW_CLOSED without another provider call; any other job is bounded by the attempts, after which the refund fails
 * PROVIDER_UNREACHABLE (the last failure was the provider not answering) or ATTEMPTS_EXHAUSTED. An explicit answer is final:
 * REJECTED fails PROVIDER_REJECTED, NOT_SUPPORTED fails NOT_SUPPORTED, COMPLETED completes. Failure details from adapters are never
 * propagated or stored: the reasons below are fixed texts.
 *
 * <p>Known limit, UNVERIFIED against the real provider: a reversal that reached the provider but whose answer was lost is retried,
 * and the provider's answer to a repeated reversal is not known. If it refuses the repeat, the refund is settled FAILED
 * (PROVIDER_REJECTED) although the money may have moved; staff reconcile such a case in the provider's portal.
 */
@Component
public class RefundJobHandler implements OutboxJobHandler {

	public static final String TYPE = "REFUND";

	/** Fixed retry reasons (stored in the job's last_error; never provider text). */
	static final String REASON_UNREACHABLE = "Provider unreachable";
	static final String REASON_NO_RESULT = "Gateway returned no result";
	static final String REASON_CREDENTIALS = "Gateway credentials unavailable";
	static final String REASON_CONCURRENT = "Concurrent modification";

	private final RefundRepository refunds;
	private final TransactionRepository transactions;
	private final GatewayResolver gateways;
	private final PaymentGatewayRegistry registry;
	private final CapabilityGuard guard;
	private final CredentialsCipher cipher;
	private final RefundSettlement settlement;
	private final Clock clock;

	public RefundJobHandler(RefundRepository refunds, TransactionRepository transactions, GatewayResolver gateways,
			PaymentGatewayRegistry registry, CapabilityGuard guard, CredentialsCipher cipher, RefundSettlement settlement,
			Clock clock) {
		this.refunds = refunds;
		this.transactions = transactions;
		this.gateways = gateways;
		this.registry = registry;
		this.guard = guard;
		this.cipher = cipher;
		this.settlement = settlement;
		this.clock = clock;
	}

	@Override
	public String type() {
		return TYPE;
	}

	@Override
	public JobOutcome handle(OutboxJob job) {
		Refund refund = refunds.findById(job.getAggregateId()).orElse(null);
		if (refund == null) {
			return JobOutcome.skipped();
		}
		if (refund.getStatus().isFinal()) {
			return JobOutcome.done();
		}
		Transaction transaction = transactions.findById(refund.getTransactionId()).orElse(null);
		if (transaction == null) {
			return JobOutcome.skipped();
		}
		try {
			return execute(job, refund, transaction);
		}
		catch (ObjectOptimisticLockingFailureException e) {
			return JobOutcome.retry(REASON_CONCURRENT);
		}
	}

	private JobOutcome execute(OutboxJob job, Refund refund, Transaction transaction) {
		TenantGateway gateway = gateways.byIds(Set.of(transaction.getTenantGatewayId()))
				.get(transaction.getTenantGatewayId());
		Optional<PaymentGatewayAdapter> found = gateway == null ? Optional.empty()
				: registry.find(gateway.getGateway().getCode());
		// The central guard again: the tenant may have switched the reversal off since the request, or the adapter may be gone.
		if (found.isEmpty() || !guard.isAvailable(gateway, Capability.REVERSAL)) {
			return settleFailed(refund, RefundFailureCode.NOT_SUPPORTED, Source.WORKER);
		}
		Instant deadline = job.getDeadlineAt();
		if (deadline != null && !clock.instant().isBefore(deadline)) {
			return settleFailed(refund, RefundFailureCode.WINDOW_CLOSED, Source.WORKER);
		}
		if (!settlement.markProcessing(refund.getId())) {
			// Settled meanwhile (a concurrent run): nothing may be sent.
			return JobOutcome.done();
		}

		String credentials;
		try {
			credentials = cipher.decrypt(gateway.getCredentialsEncrypted());
		}
		catch (RuntimeException e) {
			return JobOutcome.retry(REASON_CREDENTIALS);
		}

		ReversalResult result;
		try {
			result = found.get().reverse(new ReversalRequest(refund.getPublicId(), transaction.getPublicId(),
					transaction.getGatewayReference(), transaction.getGatewayClientRef(), refund.getAmount(),
					transaction.getAmount(), BillingConstants.CURRENCY, credentials));
		}
		catch (RuntimeException e) {
			// Outcome unknown or temporary failure; the exception is dropped on purpose: it may carry provider detail.
			return JobOutcome.retry(REASON_UNREACHABLE);
		}
		if (result == null || result.outcome() == null) {
			return JobOutcome.retry(REASON_NO_RESULT);
		}
		return switch (result.outcome()) {
			case COMPLETED -> {
				settlement.complete(refund.getId());
				yield JobOutcome.done();
			}
			case REJECTED -> settleFailed(refund, RefundFailureCode.PROVIDER_REJECTED, Source.WORKER);
			case NOT_SUPPORTED -> settleFailed(refund, RefundFailureCode.NOT_SUPPORTED, Source.WORKER);
		};
	}

	private JobOutcome settleFailed(Refund refund, RefundFailureCode code, Source source) {
		settlement.fail(refund.getId(), code, source);
		return JobOutcome.done();
	}

	/**
	 * The job ended without a result (attempts spent, or its deadline reached): the refund fails in the same database transaction
	 * that marks the job DEAD. WINDOW_CLOSED when the deadline passed, PROVIDER_UNREACHABLE when the last failure was the provider
	 * not answering, ATTEMPTS_EXHAUSTED otherwise.
	 */
	@Override
	public void onExhausted(OutboxJob job) {
		Instant deadline = job.getDeadlineAt();
		RefundFailureCode code;
		if (deadline != null && !clock.instant().isBefore(deadline)) {
			code = RefundFailureCode.WINDOW_CLOSED;
		}
		else if (REASON_UNREACHABLE.equals(job.getLastError())) {
			code = RefundFailureCode.PROVIDER_UNREACHABLE;
		}
		else {
			code = RefundFailureCode.ATTEMPTS_EXHAUSTED;
		}
		settlement.fail(job.getAggregateId(), code, Source.SYSTEM);
	}
}
