package com.kodicia.billing.transactions.usecase;

import com.kodicia.billing.transactions.adapter.GatewayFlow;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.adapter.ProviderRateLimitedException;
import com.kodicia.billing.transactions.domain.CheckoutSessionGoneException;
import com.kodicia.billing.transactions.domain.PaymentLinkUnavailableException;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.dto.PaymentAction;
import com.kodicia.billing.transactions.dto.QueueInfo;
import com.kodicia.billing.transactions.service.LinkInitiator;
import com.kodicia.billing.transactions.service.PaymentService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * Pays an authenticated session: in ONE database transaction opens the PENDING transaction, completes the session
 * and queues its job (CHARGE, or VERIFY for link gateways). A server-charged gateway is NOT called here: the outbox
 * worker charges it asynchronously, so a crash at any point never loses the charge. For a link gateway the payment
 * link is created right AFTER that transaction committed (outside any transaction) and returned as an action; if that
 * fails the transaction is failed and the caller gets a 502. When the gateway's rate budget is exhausted the link is not created here:
 * the transaction is stored QUEUED and its INITIATE_LINK job creates the link at its slot (the caller gets the queue position), or,
 * when the wait would exceed the provider's maximum, the pay is refused with a 503 before anything is created. When the provider
 * itself answers the link request with a rate limit (HTTP 429 and the like) the customer is not failed either: the transaction is
 * queued with a first 30 s backoff and the INITIATE_LINK job creates the link then (the answer carries the queue position). The
 * returned transaction is always PENDING.
 */
@Component
public class PayCheckoutSession {

	/**
	 * The PENDING transaction and, for link gateways, what the widget must do next: the {@code action} (open the payment page)
	 * or, when the link has to wait for its slot of the provider budget, the {@code queue} position (no action yet).
	 */
	public record Result(Transaction transaction, PaymentAction action, QueueInfo queue) {

		public Result(Transaction transaction, PaymentAction action) {
			this(transaction, action, null);
		}
	}

	private final PaymentService payments;
	private final PaymentGatewayRegistry registry;
	private final LinkInitiator initiator;

	public PayCheckoutSession(PaymentService payments, PaymentGatewayRegistry registry, LinkInitiator initiator) {
		this.payments = payments;
		this.registry = registry;
		this.initiator = initiator;
	}

	/** @throws com.kodicia.billing.transactions.domain.PaymentLinkUnavailableException when the link cannot be created */
	public Result execute(Long sessionId) {
		PaymentService.Opened opened;
		try {
			opened = payments.open(sessionId);
		}
		catch (ObjectOptimisticLockingFailureException | DataIntegrityViolationException e) {
			// A concurrent payment of the same session won the race.
			throw new CheckoutSessionGoneException();
		}
		if (opened.queue() != null) {
			// Stored QUEUED: the INITIATE_LINK job creates the link at its slot, never this request.
			return new Result(opened.transaction(), null, opened.queue());
		}
		PaymentGatewayAdapter adapter = registry.find(opened.gateway().getGateway().getCode())
				.filter(a -> a.flow() == GatewayFlow.LINK).orElse(null);
		if (adapter == null) {
			return new Result(opened.transaction(), null);
		}
		try {
			return new Result(opened.transaction(), initiator.initiate(opened.transaction(), opened.gateway(), adapter));
		}
		catch (ProviderRateLimitedException e) {
			// The provider itself rate limited the link request although our own budget said go: do not fail the customer. The
			// transaction is queued (LINK_QUEUED) with a first backoff of 30 s and the INITIATE_LINK job creates the link then.
			QueueInfo queued = payments.queueAfterRateLimit(opened.transaction().getId(), adapter);
			if (queued == null) {
				// Cannot be queued any more (it is no longer PENDING): behave as for any other link failure.
				payments.failInitiation(opened.transaction().getId());
				throw new PaymentLinkUnavailableException();
			}
			return new Result(opened.transaction(), null, queued);
		}
	}
}
