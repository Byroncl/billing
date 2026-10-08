package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.transactions.adapter.ChargeQuery;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.adapter.GatewayRateLimits;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionNotFoundException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * Asks a LINK gateway what happened to a transaction and applies a conclusive answer. Used by the VERIFY job and by the
 * on-demand check of the result endpoint. Confirm-then-trust: the status comes only from OUR server-to-server query with
 * the tenant's credentials. A call error is never a result: it only reports {@link Result#UNAVAILABLE}, and the
 * reasons are fixed texts (adapter messages may carry secrets and are dropped).
 *
 * <p><b>Budget.</b> Every provider query first passes the gateway's status-query budget ({@link StatusBudget}, declared by the
 * adapter; none declared = no gate at all): the on-demand check is skipped silently when there is no token ({@link Result#SKIPPED}),
 * the VERIFY job is told how long to wait ({@link Result#BUDGET_RESERVED}: a token was promised for then, so the job comes back and
 * runs WITHOUT taking another; {@link Result#BUDGET_EXHAUSTED}: nothing promised). The gate is passed, and its short transaction
 * committed, BEFORE the provider is called; a lock timeout on the budget row is {@link Result#BUDGET_BUSY} (try again in a moment).
 * A provider rate limit answer ({@code adapter.isRateLimited}) is transient: {@link Result#RATE_LIMITED}, logged once per window,
 * and it puts the gateway's bucket into debt so the next checks wait. None of these ever settles a transaction.
 *
 * <p>Runs outside any database transaction; the gateway is called with none open and the result is applied by the
 * guarded {@link PaymentService#applyResult} (only where the transition table allows it, event and webhook written in the same short transaction).
 */
@Component
public class LinkPaymentVerifier {

	/** What a check concluded; {@link #reason()} is safe to store in {@code last_error}. */
	public enum Result {
		SETTLED("Payment settled"), WAITING("Waiting for payment"), NO_CREDENTIALS("Gateway credentials unavailable"),
		UNAVAILABLE("Gateway status lookup failed"), CONFLICT("Concurrent modification"),
		/** The budget had no token: one was PROMISED for the returned time (the job redeems it, it takes no other). */
		BUDGET_RESERVED("Status query budget: token reserved"),
		/** The budget had no token and none was promised (the wait would pass the cap or the deadline): try again later. */
		BUDGET_EXHAUSTED("Status query budget exhausted"),
		/** The budget row could not be locked in time. */
		BUDGET_BUSY("Status query budget busy"),
		/** The provider answered that we are sending too many requests. */
		RATE_LIMITED("Provider rate limited the status query"),
		/** An on-demand check that was not made because the budget had no token (not an error). */
		SKIPPED("Status query skipped");

		private final String reason;

		Result(String reason) {
			this.reason = reason;
		}

		public String reason() {
			return reason;
		}
	}

	/** How a check passes the status-query budget. */
	public enum Admission {
		/** The best-effort check of the result endpoint: takes a token only if one is there, otherwise it is skipped. */
		ON_DEMAND,
		/** The VERIFY job: takes a token, or is told how long to wait for one (a token is promised when it can be). */
		WORKER,
		/** The VERIFY job coming back for a token it was promised ({@link Result#BUDGET_RESERVED}): no second token is taken. */
		WORKER_PROMISED
	}

	/** The result of a check and, when the caller must come back later, how long to wait. */
	public record Outcome(Result result, Duration retryIn) {

		static Outcome of(Result result) {
			return new Outcome(result, null);
		}
	}

	/** How long a VERIFY job waits when the budget row is locked: a short pause, then it asks again. */
	public static final Duration BUSY_RETRY = Duration.ofSeconds(5);

	/** How long a VERIFY job waits after the provider rate limited a status query. */
	public static final Duration RATE_LIMIT_RETRY = Duration.ofSeconds(30);

	private final PaymentGatewayRegistry registry;
	private final CredentialsCipher cipher;
	private final PaymentService payments;
	private final StatusBudget budget;
	private final ProviderRateLimitLog rateLimitLog;
	private final Clock clock;

	public LinkPaymentVerifier(PaymentGatewayRegistry registry, CredentialsCipher cipher, PaymentService payments,
			StatusBudget budget, ProviderRateLimitLog rateLimitLog, Clock clock) {
		this.registry = registry;
		this.cipher = cipher;
		this.payments = payments;
		this.budget = budget;
		this.rateLimitLog = rateLimitLog;
		this.clock = clock;
	}

	/**
	 * Checks the transaction with the provider and applies a conclusive answer with the given {@code source}: WORKER for the
	 * VERIFY job, PROVIDER_QUERY for the on-demand check of the result endpoint.
	 *
	 * @param admission how the check passes the status-query budget
	 * @param maxWait the longest a VERIFY job may be promised a token for (the time left until its deadline, at most
	 *        {@link StatusBudget#MAX_WAIT}); ignored by the other admissions
	 */
	public Outcome check(Transaction transaction, TenantGateway gateway, Source source, Admission admission,
			Duration maxWait) {
		Optional<PaymentGatewayAdapter> found = registry.find(gateway.getGateway().getCode());
		if (found.isEmpty() || transaction.getGatewayClientRef() == null) {
			return Outcome.of(Result.NO_CREDENTIALS);
		}
		PaymentGatewayAdapter adapter = found.get();
		String credentials;
		try {
			credentials = cipher.decrypt(gateway.getCredentialsEncrypted());
		}
		catch (RuntimeException e) {
			return Outcome.of(Result.NO_CREDENTIALS);
		}
		GatewayRateLimits limits = adapter.rateLimits();
		Outcome gate = admit(transaction.getTenantGatewayId(), limits, admission, maxWait);
		if (gate != null) {
			return gate;
		}
		Optional<ChargeResult> known;
		try {
			known = adapter.queryStatus(new ChargeQuery(transaction.getGatewayClientRef(), credentials));
		}
		catch (RuntimeException e) {
			if (adapter.isRateLimited(e)) {
				return rateLimited(transaction.getTenantGatewayId(), limits);
			}
			return Outcome.of(Result.UNAVAILABLE);
		}
		if (known == null || known.isEmpty()) {
			return Outcome.of(Result.WAITING);
		}
		try {
			payments.applyResult(transaction.getId(), known.get(), source);
			return Outcome.of(Result.SETTLED);
		}
		catch (ObjectOptimisticLockingFailureException e) {
			return Outcome.of(Result.CONFLICT);
		}
		catch (TransactionNotFoundException e) {
			return Outcome.of(Result.SETTLED);
		}
	}

	/** Passes the status-query budget: null when the provider may be called, otherwise the outcome that says why not. */
	private Outcome admit(Long tenantGatewayId, GatewayRateLimits limits, Admission admission, Duration maxWait) {
		if (admission == Admission.WORKER_PROMISED) {
			return null;
		}
		Instant now = clock.instant();
		try {
			if (admission == Admission.ON_DEMAND) {
				return budget.tryTake(tenantGatewayId, limits, now).granted() ? null : Outcome.of(Result.SKIPPED);
			}
			StatusBudget.Decision decision = budget.reserve(tenantGatewayId, limits, now, maxWait);
			if (decision.granted()) {
				return null;
			}
			return new Outcome(decision.reserved() ? Result.BUDGET_RESERVED : Result.BUDGET_EXHAUSTED, decision.delay());
		}
		catch (PessimisticLockingFailureException e) {
			// The row is held by someone else for longer than the lock timeout: nothing is wrong, ask again in a moment.
			return admission == Admission.ON_DEMAND ? Outcome.of(Result.SKIPPED) : new Outcome(Result.BUDGET_BUSY, BUSY_RETRY);
		}
	}

	private Outcome rateLimited(Long tenantGatewayId, GatewayRateLimits limits) {
		rateLimitLog.report(tenantGatewayId, "status query");
		try {
			budget.penalize(tenantGatewayId, limits, clock.instant());
		}
		catch (PessimisticLockingFailureException e) {
			// Best effort: the retry delay below already spaces this job out.
		}
		return new Outcome(Result.RATE_LIMITED, RATE_LIMIT_RETRY);
	}
}
