package com.kodicia.billing.ops;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/** The delivery attempts of one refund's webhook, oldest first. Each attempt has the shape of {@link WebhookAttemptResponse}. */
@Schema(description = "The delivery attempts of the webhook of one refund, oldest first (the most recent 200 at most).")
public record RefundWebhookAttemptsResponse(
		@Schema(description = "Public id of the refund.", example = "3f2c9a10-7b1e-4c55-8d2a-0e6b4f1a9c33") UUID refundId,
		@Schema(description = "The attempts, oldest first. Empty when the webhook was never attempted. `eventType` is "
				+ "`refund.completed` or `refund.failed`; every other field is documented on the transaction attempts.") List<WebhookAttemptResponse> attempts) {

	static RefundWebhookAttemptsResponse from(RefundWebhookRedeliveryService.Deliveries d) {
		return new RefundWebhookAttemptsResponse(d.refundPublicId(), d.attempts().stream()
				.map(a -> new WebhookAttemptResponse(a.eventId(), a.attemptNo(), a.eventType(), a.outcome().name(),
						a.httpStatus(), a.durationMs(), a.occurredAt()))
				.toList());
	}
}
