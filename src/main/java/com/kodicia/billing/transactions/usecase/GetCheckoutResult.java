package com.kodicia.billing.transactions.usecase;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.transactions.adapter.GatewayFlow;
import com.kodicia.billing.transactions.adapter.GatewayRateLimits;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.domain.CheckoutSessionGoneException;
import com.kodicia.billing.transactions.domain.CheckoutSessionStatus;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.dto.CheckoutResultResponse;
import com.kodicia.billing.transactions.dto.PaymentAction;
import com.kodicia.billing.transactions.repository.CheckoutSessionRepository;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import com.kodicia.billing.transactions.service.GatewayResolver;
import com.kodicia.billing.transactions.service.LinkPaymentVerifier;
import com.kodicia.billing.transactions.service.LinkQueue;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Outcome of the authenticated session for the widget. Whether the session may still be read (window, state, origin)
 * was decided by the checkout filter; this only refuses a session that is gone or CANCELLED.
 *
 * <p>A link-based payment that is QUEUED (its link waits for a slot of the provider's rate budget) answers phase QUEUED with
 * its {@code queue} position and estimate (one count query) and is never checked with the provider: it has no link yet.
 *
 * <p>For a link-based payment that is AWAITING_PAYMENT (link ready) it adds the {@code action} (while the link has not expired) and runs
 * an ON-DEMAND status check against the gateway so the customer sees the outcome quickly. The check is throttled to one
 * per on-demand interval per transaction (the interval the transaction's gateway adapter declares in {@link PaymentGatewayAdapter#rateLimits()}) by an atomic conditional update of {@code last_checked_at}, so
 * concurrent polls cannot stampede the gateway, and by the gateway's status-query budget: with no token available (or when the provider
 * itself answers "too many requests") the check is skipped silently, with no error and no change to the answer. Not a database
 * transaction as a whole: the gateway call runs with none open. A failed check is ignored: the answer simply stays AWAITING_PAYMENT.
 */
@Component
public class GetCheckoutResult {

	private final CheckoutSessionRepository sessions;
	private final TransactionRepository transactions;
	private final GatewayResolver gateways;
	private final PaymentGatewayRegistry registry;
	private final LinkPaymentVerifier verifier;
	private final LinkQueue queue;
	private final Clock clock;

	public GetCheckoutResult(CheckoutSessionRepository sessions, TransactionRepository transactions,
			GatewayResolver gateways, PaymentGatewayRegistry registry, LinkPaymentVerifier verifier, LinkQueue queue,
			Clock clock) {
		this.queue = queue;
		this.sessions = sessions;
		this.transactions = transactions;
		this.gateways = gateways;
		this.registry = registry;
		this.verifier = verifier;
		this.clock = clock;
	}

	/** @throws CheckoutSessionGoneException when the session no longer exists or was cancelled */
	public CheckoutResultResponse execute(Long sessionId) {
		CheckoutSession session = sessions.findById(sessionId).orElseThrow(CheckoutSessionGoneException::new);
		if (session.getStatus() == CheckoutSessionStatus.CANCELLED) {
			throw new CheckoutSessionGoneException();
		}
		Transaction transaction = transactions.findByCheckoutSessionId(session.getId()).orElse(null);
		if (transaction == null) {
			return CheckoutResultResponse.from(session, null);
		}
		if (transaction.getStatus() == TransactionStatus.QUEUED) {
			// Waiting for its slot: there is no link to show and nothing to ask the provider about (no on-demand check).
			return CheckoutResultResponse.queued(session, queue.describe(transaction, clock.instant()));
		}
		PaymentAction action = null;
		if (transaction.getStatus() == TransactionStatus.AWAITING_PAYMENT && isLive(transaction)) {
			transaction = checkOnDemand(transaction);
			if (transaction.getStatus() == TransactionStatus.AWAITING_PAYMENT) {
				action = PaymentAction.openUrl(transaction.getPaymentUrl(), transaction.getPaymentExpiresAt());
			}
		}
		return CheckoutResultResponse.from(session, transaction.getStatus(), action);
	}

	/** A link transaction whose link exists and has not expired. */
	private boolean isLive(Transaction t) {
		return t.getGatewayClientRef() != null && t.getPaymentUrl() != null && t.getPaymentExpiresAt() != null
				&& clock.instant().isBefore(t.getPaymentExpiresAt());
	}

	private Transaction checkOnDemand(Transaction transaction) {
		try {
			TenantGateway gateway = gateways.byIds(Set.of(transaction.getTenantGatewayId()))
					.get(transaction.getTenantGatewayId());
			PaymentGatewayAdapter adapter = gateway == null ? null
					: registry.find(gateway.getGateway().getCode()).orElse(null);
			// The interval is the provider's; a gateway without an adapter gets the default one.
			Duration interval = (adapter == null ? GatewayRateLimits.UNLIMITED : adapter.rateLimits())
					.onDemandCheckInterval();
			Instant now = clock.instant();
			if (transactions.claimStatusCheck(transaction.getId(), now, now.minus(interval)) != 1) {
				return transaction;
			}
			if (adapter == null || adapter.flow() != GatewayFlow.LINK) {
				return transaction;
			}
			// Best effort: with no token in the gateway's status budget (or on a provider rate limit) the check is simply not made
			// and the answer stays as it is. The on-demand check never reserves a token, so it can never delay a VERIFY job.
			verifier.check(transaction, gateway, Source.PROVIDER_QUERY, LinkPaymentVerifier.Admission.ON_DEMAND,
					Duration.ZERO);
			return transactions.findById(transaction.getId()).orElse(transaction);
		}
		catch (RuntimeException e) {
			return transaction;
		}
	}
}
