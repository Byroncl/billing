package com.kodicia.billing.ops;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/** An accepted refund webhook redelivery: the webhook is queued and the worker sends the same event at its next poll. */
@Schema(description = "A redelivery of a refund webhook that was accepted: the same event will be sent again within moments (poll "
		+ "the delivery attempts to see the result).")
public record RefundWebhookRedeliveryResponse(
		@Schema(description = "Public id of the refund.", example = "3f2c9a10-7b1e-4c55-8d2a-0e6b4f1a9c33") UUID refundId,
		@Schema(description = "The event id that will be sent again (the `Kodicia-Event-Id` header).", example = "6a7f1c52-9d3e-4b8a-a0f1-2c5e7d9b3a44") UUID eventId,
		@Schema(description = "Always `QUEUED`: the redelivery is waiting for the worker.", example = "QUEUED") String status) {

	static RefundWebhookRedeliveryResponse from(RefundWebhookRedeliveryService.Redelivery r) {
		return new RefundWebhookRedeliveryResponse(r.refundPublicId(), r.eventId(), "QUEUED");
	}
}
