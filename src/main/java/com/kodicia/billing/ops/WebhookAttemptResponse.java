package com.kodicia.billing.ops;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

/**
 * One delivery attempt of a webhook. A closed list of fields: there is no URL, header, body, signature, secret or internal id
 * (the delivery log has no column for them).
 */
@Schema(description = "One delivery attempt of the webhook of a transaction: what happened, never where it was sent or what "
		+ "was sent.")
public record WebhookAttemptResponse(
		@Schema(description = "The event id sent as the `Kodicia-Event-Id` header: the same for every attempt and every redelivery "
				+ "of the event, so the receiver can deduplicate.", example = "6a7f1c52-9d3e-4b8a-a0f1-2c5e7d9b3a44") UUID eventId,
		@Schema(description = "1, 2, 3 ... for the event; a redelivery continues the count.", example = "2") int attemptNo,
		@Schema(description = "The event: `transaction.approved`, `transaction.declined`, `transaction.canceled`, "
				+ "`transaction.expired` or `transaction.failed`.", example = "transaction.approved") String eventType,
		@Schema(description = "What happened: `OK` (the receiver answered 2xx), `HTTP_ERROR` (it answered another status), `TIMEOUT`, "
				+ "`CONNECTION_ERROR`, `BLOCKED_ADDRESS` (the configured URL resolves to a private or reserved address and was "
				+ "not called), `SKIPPED_NO_URL`, `SKIPPED_NO_SECRET` or `SECRET_UNAVAILABLE` (the signing secret could not be "
				+ "read).", example = "HTTP_ERROR") String outcome,
		@Schema(description = "The HTTP status the receiver answered, only for `OK` and `HTTP_ERROR`.", example = "503",
				nullable = true) Integer httpStatus,
		@Schema(description = "How long the attempt took on our side, in milliseconds.", example = "212") int durationMs,
		@Schema(description = "When the attempt ended (ISO-8601, UTC).", example = "2026-02-10T15:00:00Z") Instant occurredAt) {

	static WebhookAttemptResponse from(WebhookRedeliveryService.Delivery d) {
		return new WebhookAttemptResponse(d.eventId(), d.attemptNo(), d.eventType(), d.outcome().name(), d.httpStatus(),
				d.durationMs(), d.occurredAt());
	}
}
