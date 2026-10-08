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
import com.kodicia.billing.transactions.domain.TransactionStatus;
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
 * Every query first passes the gateway's status-query budget ({@link StatusBudget}): with no token the job is DEFERRED (an explicit
 * delay that is not a failed attempt and leaves the deadline alone), so the budget only delays checks, never makes them more frequent
 * and never holds back the deadline; a provider rate limit answer defers it 30 s the same way.
 * A QUEUED transaction (its link is created later by the INITIATE_LINK job) is never queried: it just keeps waiting until its
 * deadline, counted from its queue slot.
 */
@Component
public class PaymentVerifyJobHandler implements OutboxJobHandler {

	public static final String TYPE = "VERIFY";

	/**
	 * The fixed reason {@link ProviderHints} stores in the {@code last_error} of a job it made due because the provider notified a hint:
	 * the next run applies its answer with the source NOTIFICATION. The next outcome of the job replaces it.
	 */
	public static final String NOTIFIED_REASON = "Provider notified";

	/** First check after the pay. */
	public static final Duration FIRST_DELAY = Duration.ofSeconds(5);
	/** Extra time after the link expiry during which a late approval is still honoured. */
	public static final Duration GRACE = Duration.ofMinutes(2);
	/** The outbox deadline sits this much after the handler's own deadline: it is only a safety net. */
	public static final Duration DEADLINE_SLACK = Duration.ofMinutes(1);

	private static final List<Duration> SCHEDULE = List.of(Duration.ofSeconds(5), Duration.ofSeconds(5),
			Duration.ofSeconds(10), Duration.ofSeconds(10), Duration.ofSeconds(15), Duration.ofSeconds(15));
	private static final Duration STEADY = Duration.ofSeconds(30);
	/** A deferral waits at least this long (the outbox needs a positive delay). */
	private static final Duration MIN_DEFERRAL = Duration.ofMillis(1);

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
		Instant now = clock.instant();
		Instant deadline = deadline(transaction, adapter.get());
		if (!now.isBefore(deadline)) {
			try {
				payments.expireIfInFlight(transaction.getId(), Source.WORKER);
				return JobOutcome.done();
			}
			catch (ObjectOptimisticLockingFailureException e) {
				return JobOutcome.retry("Concurrent modification", delay);
			}
		}
		if (transaction.getStatus() == TransactionStatus.QUEUED) {
			// No link exists yet (it is created by the INITIATE_LINK job at its slot): there is nothing to ask the provider about,
			// and a status query here would spend the provider's budget for nothing. Only the deadline above can end the wait.
			return JobOutcome.retry("Waiting for the payment link", delay);
		}
		// The status-query budget: a token is promised for at most the time left to the deadline (and never more than the cap), so
		// the budget can only delay a check, never push it past the moment the deadline finalizes the transaction. A job that was
		// told last time "a token is reserved for you" comes back for it and takes no second one.
		Duration left = Duration.between(now, deadline);
		Duration maxWait = left.compareTo(StatusBudget.MAX_WAIT) < 0 ? left : StatusBudget.MAX_WAIT;
		LinkPaymentVerifier.Admission admission = LinkPaymentVerifier.Result.BUDGET_RESERVED.reason()
				.equals(job.getLastError()) ? LinkPaymentVerifier.Admission.WORKER_PROMISED
						: LinkPaymentVerifier.Admission.WORKER;
		// A job that a provider notification made due (ProviderHints marks it with a fixed reason, never with payload data) applies its
		// answer with the source NOTIFICATION: the status still comes only from this server-to-server query, the source says what triggered it.
		Source source = NOTIFIED_REASON.equals(job.getLastError()) ? Source.NOTIFICATION : Source.WORKER;
		LinkPaymentVerifier.Outcome outcome = verifier.check(transaction, gateway, source, admission, maxWait);
		return switch (outcome.result()) {
			case SETTLED -> JobOutcome.done();
			// Waiting for a token, or for the provider to calm down, is not a failed attempt: the job keeps its place in the
			// 5, 5, 10, 10, 15, 15, 30 s schedule and its deadline; only its next run moves.
			case BUDGET_RESERVED, BUDGET_EXHAUSTED, BUDGET_BUSY, RATE_LIMITED ->
				JobOutcome.defer(outcome.result().reason(), atLeast(outcome.retryIn(), MIN_DEFERRAL));
			default -> JobOutcome.retry(outcome.result().reason(), delay);
		};
	}

	private static Duration atLeast(Duration wait, Duration minimum) {
		return wait == null || wait.compareTo(minimum) < 0 ? minimum : wait;
	}

	/**
	 * When waiting ends: the link expiry plus the grace. When the link was never stored the expiry is the link TTL counted from
	 * when the link was due to be created: the slot of a queued transaction (so the queue wait is not charged to the TTL),
	 * otherwise the creation of the transaction.
	 */
	static Instant deadline(Transaction transaction, PaymentGatewayAdapter adapter) {
		Instant linkDue = transaction.getLinkSlotAt() != null ? transaction.getLinkSlotAt() : transaction.getCreatedAt();
		Instant expiry = transaction.getPaymentExpiresAt() != null ? transaction.getPaymentExpiresAt()
				: linkDue.plus(adapter.linkTtl());
		return expiry.plus(GRACE);
	}

	/**
	 * The hard deadline of the VERIFY and INITIATE_LINK jobs: a safety net that sits {@link #DEADLINE_SLACK} after the handler's
	 * own deadline for a link due at {@code linkDue} (the creation of the transaction, or the slot of a queued one).
	 */
	public static Instant outboxDeadline(Instant linkDue, PaymentGatewayAdapter adapter) {
		return linkDue.plus(adapter.linkTtl()).plus(GRACE).plus(DEADLINE_SLACK);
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
