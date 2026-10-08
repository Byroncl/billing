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
 * and its link has not expired; {@code phase} and {@code queue} only while the payment is QUEUED (queue) or its link is ready (phase).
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
				+ "Absent otherwise.", nullable = true) PaymentAction action,
		@JsonInclude(JsonInclude.Include.NON_NULL) @Schema(description = "Present only for a link-based payment in one of two phases: `QUEUED` (waiting for its turn to create the payment link: see `queue`; no `action` yet) "
				+ "or `AWAITING_PAYMENT` (the link is ready: see `action`). Absent for every other state, including the final ones and gateways charged by the server.", nullable = true) PaymentPhase phase,
		@JsonInclude(JsonInclude.Include.NON_NULL) @Schema(description = "Present only while `phase` is `QUEUED`: the `position` in line and the `estimatedWaitSeconds` until the payment link is created. "
				+ "Absent otherwise. Nothing about other customers is exposed beyond the position number.", nullable = true) QueueInfo queue) {

	public static CheckoutResultResponse from(CheckoutSession session, TransactionStatus paymentStatus) {
		return from(session, paymentStatus, null);
	}

	/** {@code phase} is AWAITING_PAYMENT exactly when the {@code action} (the ready link) is present. */
	public static CheckoutResultResponse from(CheckoutSession session, TransactionStatus paymentStatus,
			PaymentAction action) {
		return new CheckoutResultResponse(session.getStatus(), paymentStatus, session.getCompletedAt(), action,
				action == null ? null : PaymentPhase.AWAITING_PAYMENT, null);
	}

	/** A payment waiting for its slot to create the link: phase QUEUED with its place in line, no action. */
	public static CheckoutResultResponse queued(CheckoutSession session, QueueInfo queue) {
		return new CheckoutResultResponse(session.getStatus(), TransactionStatus.QUEUED, session.getCompletedAt(), null,
				PaymentPhase.QUEUED, queue);
	}
}
