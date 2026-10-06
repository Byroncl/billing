package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.util.UUID;

/** Result of paying a session from the widget. */
public record PaymentResponse(UUID transactionPublicId, TransactionStatus status) {

	public static PaymentResponse from(Transaction t) {
		return new PaymentResponse(t.getPublicId(), t.getStatus());
	}
}
