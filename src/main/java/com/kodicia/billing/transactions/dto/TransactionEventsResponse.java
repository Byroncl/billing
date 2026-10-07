package com.kodicia.billing.transactions.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/**
 * The status timeline of one transaction. An envelope (like the report responses) rather than a bare array so fields can
 * be added later. A transaction has a handful of events by construction (at most CREATED, LINK_QUEUED, LINK_CREATED and one
 * final event), so the timeline is never paginated.
 */
@Schema(description = "The status timeline of one transaction, oldest first. It has a handful of entries (at most four), so it "
		+ "is not paginated.")
public record TransactionEventsResponse(
		@Schema(description = "Public id of the transaction.", example = "0b1f6a52-3c1d-4a47-9d1e-5f3a8c2e7b10") UUID transactionId,
		@Schema(description = "Events ordered by `occurredAt` and then by the order they were recorded.") List<TransactionEventResponse> events) {
}
