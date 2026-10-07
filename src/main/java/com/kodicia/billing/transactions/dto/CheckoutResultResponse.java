package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.domain.CheckoutSessionStatus;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * What the widget may learn about the outcome of the payment it made: nothing but these three fields (no amount, ids,
 * tenant data, gateway reference or metadata).
 */
@Schema(description = "Outcome of the checkout session for the customer-facing screen. The tenant's signed webhook "
		+ "remains the source of truth.")
public record CheckoutResultResponse(
		@Schema(description = "OPEN until the session is paid, then COMPLETED.", allowableValues = { "OPEN", "COMPLETED" }) CheckoutSessionStatus sessionStatus,
		@Schema(description = "Status of the payment; null while the session is still OPEN.", nullable = true) TransactionStatus paymentStatus,
		@Schema(description = "When the session was paid (ISO-8601, UTC); null while OPEN.", nullable = true) Instant completedAt) {

	public static CheckoutResultResponse from(CheckoutSession session, TransactionStatus paymentStatus) {
		return new CheckoutResultResponse(session.getStatus(), paymentStatus, session.getCompletedAt());
	}
}
