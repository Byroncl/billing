package com.kodicia.billing.transactions.usecase;

import com.kodicia.billing.transactions.adapter.GatewayFlow;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.domain.CheckoutSessionGoneException;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.dto.PaymentAction;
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
 * fails the transaction is failed and the caller gets a 502. The returned transaction is always PENDING.
 */
@Component
public class PayCheckoutSession {

	/** The PENDING transaction and, for link gateways, what the widget must do next. */
	public record Result(Transaction transaction, PaymentAction action) {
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
		PaymentGatewayAdapter adapter = registry.find(opened.gateway().getGateway().getCode())
				.filter(a -> a.flow() == GatewayFlow.LINK).orElse(null);
		if (adapter == null) {
			return new Result(opened.transaction(), null);
		}
		return new Result(opened.transaction(), initiator.initiate(opened.transaction(), opened.gateway(), adapter));
	}
}
