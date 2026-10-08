package com.kodicia.billing.ops;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/** The delivery attempts of one transaction's webhook, oldest first. */
@Schema(description = "The delivery attempts of the webhook of one transaction, oldest first (the most recent 200 at most).")
public record WebhookAttemptsResponse(
		@Schema(description = "Public id of the transaction.", example = "0b1f6a52-3c1d-4a47-9d1e-5f3a8c2e7b10") UUID transactionId,
		@Schema(description = "The attempts, oldest first. Empty when the webhook was never attempted.") List<WebhookAttemptResponse> attempts) {

	static WebhookAttemptsResponse from(WebhookRedeliveryService.Deliveries d) {
		return new WebhookAttemptsResponse(d.transactionPublicId(), d.attempts().stream().map(WebhookAttemptResponse::from).toList());
	}
}
