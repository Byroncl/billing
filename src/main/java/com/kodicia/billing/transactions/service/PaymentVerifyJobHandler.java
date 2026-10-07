package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobHandler;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionNotFoundException;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * Learns the outcome of a link-based payment by querying the gateway (the payment page does not call back). Runs
 * outside any database transaction. While the customer has not paid it keeps waiting with its own schedule (5 s, 5 s,
 * 10 s, 10 s, 15 s, 15 s, then every 30 s) until the link expiry plus a 2-minute grace, then finalizes the in-flight transaction through
 * {@link PaymentService#expireIfInFlight}: EXPIRED (reason LINK_TTL_ELAPSED) when its link was created and went unpaid, FAILED (reason
 * LINK_CREATION_FAILED) when the link was never created. Errors calling the gateway are transient retries with fixed reasons and never finalize anything.
 */
@Component
public class PaymentVerifyJobHandler implements OutboxJobHandler {

	public static final String TYPE = "VERIFY";

	/** First check after the pay. */
	public static final Duration FIRST_DELAY = Duration.ofSeconds(5);
	/** Extra time after the link expiry during which a late approval is still honoured. */
	public static final Duration GRACE = Duration.ofMinutes(2);
	/** The outbox deadline sits this much after the handler's own deadline: it is only a safety net. */
	public static final Duration DEADLINE_SLACK = Duration.ofMinutes(1);

	private static final List<Duration> SCHEDULE = List.of(Duration.ofSeconds(5), Duration.ofSeconds(5),
			Duration.ofSeconds(10), Duration.ofSeconds(10), Duration.ofSeconds(15), Duration.ofSeconds(15));
	private static final Duration STEADY = Duration.ofSeconds(30);

	private final TransactionRepository transactions;
	private final GatewayResolver gateways;
	private final PaymentGatewayRegistry registry;
	private final LinkPaymentVerifier verifier;
	private final PaymentService payments;
	private final Clock clock;

	public PaymentVerifyJobHandler(TransactionRepository transactions, GatewayResolver gateways,
			PaymentGatewayRegistry registry, LinkPaymentVerifier verifier, PaymentService payments, Clock clock) {
		this.transactions = transactions;
		this.gateways = gateways;
		this.registry = registry;
		this.verifier = verifier;
		this.payments = payments;
		this.clock = clock;
	}

	@Override
	public String type() {
		return TYPE;
	}

	/** Delay before the next check once {@code failedAttempts} checks have already happened. */
	static Duration delayAfter(int failedAttempts) {
		return failedAttempts < SCHEDULE.size() ? SCHEDULE.get(Math.max(failedAttempts, 0)) : STEADY;
	}

	@Override
	public JobOutcome handle(OutboxJob job) {
		Transaction transaction = transactions.findById(job.getAggregateId()).orElse(null);
		if (transaction == null) {
			return JobOutcome.skipped();
		}
		if (!transaction.getStatus().isInFlight()) {
			return JobOutcome.done();
		}
		TenantGateway gateway = gateways.byIds(Set.of(transaction.getTenantGatewayId()))
				.get(transaction.getTenantGatewayId());
		if (gateway == null) {
			return JobOutcome.skipped();
		}
		Optional<PaymentGatewayAdapter> adapter = registry.find(gateway.getGateway().getCode());
		if (adapter.isEmpty()) {
			return JobOutcome.skipped();
		}
		Duration delay = delayAfter(job.getAttempts());
		if (!clock.instant().isBefore(deadline(transaction, adapter.get()))) {
			try {
				payments.expireIfInFlight(transaction.getId(), Source.WORKER);
				return JobOutcome.done();
			}
			catch (ObjectOptimisticLockingFailureException e) {
				return JobOutcome.retry("Concurrent modification", delay);
			}
		}
		LinkPaymentVerifier.Result result = verifier.check(transaction, gateway, Source.WORKER);
		return result == LinkPaymentVerifier.Result.SETTLED ? JobOutcome.done()
				: JobOutcome.retry(result.reason(), delay);
	}

	/** When waiting ends: the link expiry plus the grace (creation + link TTL when the link was never stored). */
	static Instant deadline(Transaction transaction, PaymentGatewayAdapter adapter) {
		Instant expiry = transaction.getPaymentExpiresAt() != null ? transaction.getPaymentExpiresAt()
				: transaction.getCreatedAt().plus(adapter.linkTtl());
		return expiry.plus(GRACE);
	}

	/** The outbox deadline passed: the transaction, if still in flight, is finalized by the same shared deadline rule as the handler (source SYSTEM). */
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
