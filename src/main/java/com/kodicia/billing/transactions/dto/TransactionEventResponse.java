package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * One entry of a transaction's status timeline. Only fixed codes: never an internal id, a payment URL, a secret or free
 * text from a provider. Nulls are serialized explicitly.
 */
@Schema(description = "One change of a transaction's status. Only fixed codes, never provider free text or links.")
public record TransactionEventResponse(
		@Schema(description = "Status before the change; null for the creation event.", nullable = true,
				example = "AWAITING_PAYMENT") TransactionStatus fromStatus,
		@Schema(description = "Status after the change.", example = "APPROVED") TransactionStatus toStatus,
		@Schema(description = "What happened: CREATED, LINK_QUEUED, LINK_CREATED, LINK_FAILED, APPROVED, DECLINED, CANCELED, "
				+ "EXPIRED or FAILED, or PROVIDER_NOTIFIED: the provider notified a hint and the backend is checking, a status-neutral event "
				+ "(`fromStatus` equals `toStatus`, `providerStatus` is the fixed code the provider sent or null, source NOTIFICATION; the check "
				+ "then applies its own result), or REFUND_REQUESTED, REFUND_COMPLETED or REFUND_FAILED: the history of a refund, also "
				+ "status-neutral (a refund never changes the transaction status).", example = "APPROVED") EventType eventType,
		@Schema(description = "Why, when there is a fixed reason: PROVIDER_APPROVED, PROVIDER_DECLINED, PROVIDER_CANCELED, "
				+ "PROVIDER_FAILED, LINK_TTL_ELAPSED, LINK_CREATION_FAILED, ATTEMPTS_EXHAUSTED or PROVIDER_UNREACHABLE; for the "
				+ "refund events REFUND_CUSTOMER_REQUEST, REFUND_DUPLICATE, REFUND_FRAUD, REFUND_OTHER (the requester's reason), "
				+ "REFUND_PROVIDER_CONFIRMED, REFUND_NOT_SUPPORTED, REFUND_WINDOW_CLOSED, REFUND_PROVIDER_REJECTED (plus "
				+ "ATTEMPTS_EXHAUSTED and PROVIDER_UNREACHABLE); null otherwise.", nullable = true, example = "PROVIDER_APPROVED") ReasonCode reasonCode,
		@Schema(description = "What recorded the change: WIDGET (the customer's own request), WORKER (background job), "
				+ "PROVIDER_QUERY (on-demand status check), NOTIFICATION (provider notification), SYSTEM (platform "
				+ "safety nets) or API (a refund request made through the API).", example = "WORKER") Source source,
		@Schema(description = "The provider's own short status code when it gave one (for example `3`); null otherwise.",
				nullable = true, example = "3") String providerStatus,
		@Schema(description = "When the change happened (ISO-8601, UTC).", example = "2026-02-10T15:00:20Z") Instant occurredAt) {

	public static TransactionEventResponse from(TransactionEvent e) {
		return new TransactionEventResponse(e.getFromStatus(), e.getToStatus(), e.getEventType(), e.getReasonCode(),
				e.getSource(), e.getProviderStatus(), e.getOccurredAt());
	}
}
