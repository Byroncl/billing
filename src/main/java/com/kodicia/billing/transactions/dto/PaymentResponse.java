package com.kodicia.billing.transactions.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.util.UUID;

/** Result of paying a session from the widget. */
public record PaymentResponse(@Schema(example = "3f0c9d1e-5b7a-4c2e-9a41-0d6f8e2b7c11") UUID transactionPublicId, TransactionStatus status,
		@JsonInclude(JsonInclude.Include.NON_NULL) @Schema(description = "Present only for gateways whose payment page the customer must open (for example Payphone): "
				+ "`{type: OPEN_URL, url, expiresAt}`. The widget opens `url` in a new window or tab and then polls the result. "
				+ "Absent for gateways charged by the server.", nullable = true) PaymentAction action,
		@JsonInclude(JsonInclude.Include.NON_NULL) @Schema(description = "Present only when the payment link could not be created yet because the payment provider account is at its rate budget: `QUEUED` (the payment waits for its turn; see `queue`, no `action` yet). "
				+ "Absent when the link was created right away or the gateway is charged by the server.", nullable = true) PaymentPhase phase,
		@JsonInclude(JsonInclude.Include.NON_NULL) @Schema(description = "Present only with `phase` `QUEUED`: the `position` in line and the `estimatedWaitSeconds` until the payment link is created. Keep polling the result: it shows `action` once the link is ready.", nullable = true) QueueInfo queue) {

	public static PaymentResponse from(Transaction t) {
		return new PaymentResponse(t.getPublicId(), TransactionStatus.PENDING, null, null, null);
	}

	/** The link has to wait for its slot: status stays PENDING (the T15 contract), phase QUEUED with the place in line, no action. */
	public static PaymentResponse queued(Transaction t, QueueInfo queue) {
		return new PaymentResponse(t.getPublicId(), TransactionStatus.PENDING, null, PaymentPhase.QUEUED, queue);
	}

	public static PaymentResponse from(Transaction t, PaymentAction action) {
		// Always the initial status: a link gateway moves to AWAITING_PAYMENT right after, but the pay answer is
		// "accepted, poll the result" whatever the timing (the T15 contract).
		return new PaymentResponse(t.getPublicId(), TransactionStatus.PENDING, action, null, null);
	}
}
