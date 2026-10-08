package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundFailureCode;
import com.kodicia.billing.transactions.domain.RefundReason;
import com.kodicia.billing.transactions.domain.RefundStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A refund as the merchant sees it: public ids and fixed codes only. No internal id, no tenant, no requester, no idempotency data,
 * no provider text.
 */
@Schema(name = "Refund", description = "A request to give money back for an approved transaction. The transaction keeps its status; "
		+ "its `refundedAmount` grows when a refund is COMPLETED.")
public record RefundResponse(
		@Schema(description = "Public id of the refund.", example = "6b0d2a83-3e1c-4e0e-8d52-6c1a4b6f9a10") UUID publicId,
		@Schema(description = "Public id of the refunded transaction.", example = "0b1f6a52-3c1d-4a47-9d1e-5f3a8c2e7b10") UUID transactionId,
		@Schema(description = "Amount refunded in USD, 2 decimals.", example = "25.50") BigDecimal amount,
		@Schema(description = "Currency, always USD.", example = "USD") String currency,
		@Schema(description = "REQUESTED (recorded, waiting for the gateway), PROCESSING (being sent to the gateway), COMPLETED "
				+ "(the gateway reversed the payment) or FAILED (it could not be done; see `failureCode`). COMPLETED and FAILED "
				+ "are final.", example = "REQUESTED") RefundStatus status,
		@Schema(description = "Why the refund was asked for, as sent by the requester.", example = "CUSTOMER_REQUEST") RefundReason reasonCode,
		@Schema(description = "Why a FAILED refund failed (NOT_SUPPORTED, WINDOW_CLOSED, PROVIDER_REJECTED, PROVIDER_UNREACHABLE, "
				+ "ATTEMPTS_EXHAUSTED); null in every other status.", nullable = true) RefundFailureCode failureCode,
		@Schema(description = "When the refund was requested (ISO-8601, UTC).", example = "2026-02-10T15:00:00Z") Instant createdAt,
		@Schema(description = "When it last changed (ISO-8601, UTC).", example = "2026-02-10T15:00:20Z") Instant updatedAt) {

	public static RefundResponse from(Refund r, UUID transactionPublicId) {
		return new RefundResponse(r.getPublicId(), transactionPublicId, r.getAmount(), BillingConstants.CURRENCY,
				r.getStatus(), r.getReasonCode(), r.getFailureCode(), r.getCreatedAt(), r.getUpdatedAt());
	}
}
