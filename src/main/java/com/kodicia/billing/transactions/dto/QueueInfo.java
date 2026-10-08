package com.kodicia.billing.transactions.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** Where a queued payment stands: its place in the line of its payment provider account and the time left. */
@Schema(description = "Where a queued payment stands in the line for its payment link.")
public record QueueInfo(
		@Schema(description = "Place in the line: 1 is next. Counts only the waiting payments of the same payment provider account.", example = "3") int position,
		@Schema(description = "Estimated seconds until the payment link is created (rounded up, never negative).", example = "12") long estimatedWaitSeconds) {
}
