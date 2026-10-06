package com.kodicia.billing.transactions.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.util.UUID;

/** Result of paying a session from the widget. */
public record PaymentResponse(@Schema(example = "3f0c9d1e-5b7a-4c2e-9a41-0d6f8e2b7c11") UUID transactionPublicId, TransactionStatus status) {

	public static PaymentResponse from(Transaction t) {
		return new PaymentResponse(t.getPublicId(), t.getStatus());
	}
}
