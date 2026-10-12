package com.kodicia.billing.ops;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

/** One entry of the staff audit trail. The actor is shown by public id and name only (no e-mail, no internal id). */
@Schema(description = "One audited staff action. The actor is exposed as public id and name only.")
public record AuditEntryResponse(
		@Schema(description = "What was done: OUTBOX_RETRY, OUTBOX_CANCEL, WEBHOOK_REDELIVER, ROLE_CREATE, ROLE_UPDATE, ROLE_DELETE, ROLE_ASSIGN, ROLE_UNASSIGN or REFUND_REQUEST.", example = "OUTBOX_RETRY") AdminAction action,
		@Schema(description = "Kind of object it was aimed at: OUTBOX_JOB, TRANSACTION, ROLE, PLATFORM_USER or TENANT_USER.", example = "OUTBOX_JOB") AuditTargetType targetType,
		@Schema(description = "Public id of that object.", example = "5d1c2f0e-8a47-4b54-bd2f-0a9e5f3c7a11") UUID targetPublicId,
		@Schema(description = "OK when the action took effect; otherwise the fixed reason it was refused: STATE_NOT_ALLOWED "
				+ "(generic, older rows), TRANSACTION_FINAL, TRANSACTION_NOT_FINAL, JOB_IN_FLIGHT, RATE_LIMITED, JOB_DONE, JOB_PROCESSING, "
				+ "JOB_SKIPPED, NO_WEBHOOK_JOB, REFUND_NOT_FINAL or, for a refused refund request, TRANSACTION_NOT_APPROVED, "
				+ "CAPABILITY_UNAVAILABLE, PARTIAL_NOT_SUPPORTED, WINDOW_CLOSED, AMOUNT_EXCEEDS_REFUNDABLE.", example = "OK") AuditResult resultCode,
		@Schema(description = "When it happened (ISO-8601, UTC).", example = "2026-02-10T15:00:00Z") Instant occurredAt,
		Actor actor) {

	@Schema(description = "The platform user who acted.")
	public record Actor(
			@Schema(description = "Public id of the platform user.", example = "9c5b94b1-35ad-49bb-b118-8e8fc24abf80") UUID publicId,
			@Schema(description = "First and last name of the platform user.", example = "Ana Torres") String name) {
	}

	public static AuditEntryResponse from(AdminAuditQueries.Row r) {
		return new AuditEntryResponse(r.action(), r.targetType(), r.targetPublicId(), r.result(), r.occurredAt(),
				new Actor(r.actorPublicId(), (r.actorFirstName() + " " + r.actorLastName()).trim()));
	}
}
