package com.kodicia.billing.ops;

import com.kodicia.billing.outbox.OutboxStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

/**
 * An outbox job as staff see it. Public ids only: no internal id, and never the job payload. {@code lastError} is the fixed
 * reason the handler stored (for example {@code HTTP_503}, {@code TIMEOUT}, {@code BLOCKED_ADDRESS}), never a response body.
 */
@Schema(description = "An outbox (background) job with its owning transaction and tenant. The payload and internal ids are never "
		+ "exposed; `lastError` is a fixed reason text.")
public record OutboxJobResponse(
		@Schema(description = "Public id of the job (use it in the retry and cancel calls).", example = "5d1c2f0e-8a47-4b54-bd2f-0a9e5f3c7a11") UUID publicId,
		@Schema(description = "Job type: CHARGE, VERIFY, INITIATE_LINK, WEBHOOK, REFUND (a refund sent to the gateway) or REFUND_WEBHOOK (the refund.completed or refund.failed webhook).", example = "WEBHOOK") String type,
		@Schema(description = "PENDING (waiting for its next attempt), PROCESSING (claimed by a worker), DONE, SKIPPED (not "
				+ "processed or canceled) or DEAD (attempts ran out).", example = "DEAD") OutboxStatus status,
		@Schema(description = "Failed attempts so far.", example = "8") int attempts,
		@Schema(description = "Attempts allowed before the job goes DEAD (jobs with a deadline end at the deadline instead).", example = "8") int maxAttempts,
		@Schema(description = "When the next attempt is due (ISO-8601, UTC).", example = "2026-02-10T15:00:00Z") Instant nextAttemptAt,
		@Schema(description = "When a worker claimed it, while PROCESSING.", example = "2026-02-10T15:00:05Z", nullable = true) Instant lockedAt,
		@Schema(description = "Hard deadline of the job, when it has one.", example = "2026-02-10T15:10:00Z", nullable = true) Instant deadlineAt,
		@Schema(description = "Fixed reason of the last failed attempt, if any.", example = "HTTP_503", nullable = true) String lastError,
		@Schema(description = "When the job was created.", example = "2026-02-10T14:00:00Z") Instant createdAt,
		@Schema(description = "When the job last changed.", example = "2026-02-10T15:00:00Z") Instant updatedAt,
		@Schema(description = "Public id of the transaction the job belongs to.", example = "0b1f6a52-3c1d-4a47-9d1e-5f3a8c2e7b10", nullable = true) UUID transactionPublicId,
		@Schema(description = "Public id of the owning tenant.", example = "3f2504e0-4f89-41d3-9a0c-0305e82c3301", nullable = true) UUID tenantPublicId,
		@Schema(description = "Name of the owning tenant.", example = "Acme Store", nullable = true) String tenantName,
		@Schema(description = "Slug of the owning tenant.", example = "acme-store", nullable = true) String tenantSlug) {

	public static OutboxJobResponse from(OutboxOpsQueries.JobRow r) {
		return new OutboxJobResponse(r.publicId(), r.type(), r.status(), r.attempts(), r.maxAttempts(), r.nextAttemptAt(),
				r.lockedAt(), r.deadlineAt(), r.lastError(), r.createdAt(), r.updatedAt(), r.transactionPublicId(),
				r.tenantPublicId(), r.tenantName(), r.tenantSlug());
	}
}
