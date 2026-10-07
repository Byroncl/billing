package com.kodicia.billing.transactions.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.domain.CheckoutSessionStatus;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * What the widget may learn about the outcome of the payment it made: nothing but these fields (no amount, ids,
 * tenant data, gateway reference or metadata). {@code action} appears only while a link-based payment is AWAITING_PAYMENT
 * and its link has not expired.
 */
@Schema(description = "Outcome of the checkout session for the customer-facing screen. The tenant's signed webhook "
		+ "remains the source of truth.")
public record CheckoutResultResponse(
		@Schema(description = "OPEN until the session is paid, then COMPLETED.", allowableValues = { "OPEN", "COMPLETED" }) CheckoutSessionStatus sessionStatus,
		@Schema(description = "Status of the payment; null while the session is still OPEN. In flight (keep polling): PENDING, QUEUED, "
				+ "AWAITING_PAYMENT. Final: APPROVED, DECLINED, CANCELED, EXPIRED, FAILED.", nullable = true) TransactionStatus paymentStatus,
		@Schema(description = "When the session was paid (ISO-8601, UTC); null while OPEN.", nullable = true) Instant completedAt,
		@JsonInclude(JsonInclude.Include.NON_NULL) @Schema(description = "Present only while a link-based payment (for example Payphone) is AWAITING_PAYMENT "
				+ "and its link has not expired: `{type: OPEN_URL, url, expiresAt}`, so the widget can reopen the payment page. "
				+ "Absent otherwise.", nullable = true) PaymentAction action) {

	public static CheckoutResultResponse from(CheckoutSession session, TransactionStatus paymentStatus) {
		return from(session, paymentStatus, null);
	}

	public static CheckoutResultResponse from(CheckoutSession session, TransactionStatus paymentStatus,
			PaymentAction action) {
		return new CheckoutResultResponse(session.getStatus(), paymentStatus, session.getCompletedAt(), action);
	}
}
