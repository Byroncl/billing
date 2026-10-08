package com.kodicia.billing.ops;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/** An accepted redelivery: the webhook is queued and the worker sends the same event at its next poll. */
@Schema(description = "A redelivery that was accepted: the same event will be sent again within moments (poll the delivery "
		+ "attempts to see the result).")
public record WebhookRedeliveryResponse(
		@Schema(description = "Public id of the transaction.", example = "0b1f6a52-3c1d-4a47-9d1e-5f3a8c2e7b10") UUID transactionId,
		@Schema(description = "The event id that will be sent again (the `Kodicia-Event-Id` header).", example = "6a7f1c52-9d3e-4b8a-a0f1-2c5e7d9b3a44") UUID eventId,
		@Schema(description = "Always `QUEUED`: the redelivery is waiting for the worker.", example = "QUEUED") String status) {

	static WebhookRedeliveryResponse from(WebhookRedeliveryService.Redelivery r) {
		return new WebhookRedeliveryResponse(r.transactionPublicId(), r.eventId(), "QUEUED");
	}
}
