package com.kodicia.billing.transactions.usecase;

import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.domain.CheckoutSessionGoneException;
import com.kodicia.billing.transactions.domain.CheckoutSessionStatus;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.dto.CheckoutResultResponse;
import com.kodicia.billing.transactions.repository.CheckoutSessionRepository;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only outcome of the authenticated session for the widget. Whether the session may still be read (window,
 * state, origin) was decided by the checkout filter; this only refuses a session that is gone or CANCELLED.
 */
@Component
public class GetCheckoutResult {

	private final CheckoutSessionRepository sessions;
	private final TransactionRepository transactions;

	public GetCheckoutResult(CheckoutSessionRepository sessions, TransactionRepository transactions) {
		this.sessions = sessions;
		this.transactions = transactions;
	}

	/** @throws CheckoutSessionGoneException when the session no longer exists or was cancelled */
	@Transactional(readOnly = true)
	public CheckoutResultResponse execute(Long sessionId) {
		CheckoutSession session = sessions.findById(sessionId).orElseThrow(CheckoutSessionGoneException::new);
		if (session.getStatus() == CheckoutSessionStatus.CANCELLED) {
			throw new CheckoutSessionGoneException();
		}
		return CheckoutResultResponse.from(session, transactions.findByCheckoutSessionId(session.getId())
				.map(Transaction::getStatus).orElse(null));
	}
}
