package com.kodicia.billing.transactions.usecase;

import com.kodicia.billing.transactions.domain.CheckoutSessionGoneException;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.service.PaymentService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * Pays an authenticated session: in ONE database transaction opens the PENDING transaction, completes the session
 * and queues the CHARGE job. The gateway is NOT called here: the outbox worker charges it asynchronously, so a
 * crash at any point never loses the charge. The returned transaction is always PENDING.
 */
@Component
public class PayCheckoutSession {

	private final PaymentService payments;

	public PayCheckoutSession(PaymentService payments) {
		this.payments = payments;
	}

	public Transaction execute(Long sessionId) {
		try {
			return payments.open(sessionId).transaction();
		}
		catch (ObjectOptimisticLockingFailureException | DataIntegrityViolationException e) {
			// A concurrent payment of the same session won the race.
			throw new CheckoutSessionGoneException();
		}
	}
}
