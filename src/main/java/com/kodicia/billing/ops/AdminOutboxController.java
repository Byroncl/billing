package com.kodicia.billing.ops;

import com.kodicia.billing.auth.PlatformContext;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.shared.InvalidQueryException;
import com.kodicia.billing.shared.PageResponse;
import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin API (platform bearer token, enforced by the platform filter for the whole {@code /api/v1/admin} prefix): what staff
 * need when background work fails. Views never show the job payload or an internal id. The two actions write one audit row
 * each (see the audit endpoint) in the same transaction as their effect.
 */
@Tag(name = "Admin ops: outbox", description = "Background jobs (charges, status checks, payment links, webhooks): summary, list, "
		+ "detail and the audited retry and cancel actions.")
@RestController
@RequestMapping("/api/v1/admin/ops/outbox")
public class AdminOutboxController {

	private static final String JOB_ID = "Public id of the outbox job (the `publicId` the list and detail return).";

	private final OutboxOpsService ops;
	private final Clock clock;

	public AdminOutboxController(OutboxOpsService ops, Clock clock) {
		this.ops = ops;
		this.clock = clock;
	}

	@GetMapping("/summary")
	@RequiresPermission("ops:read")
	@Operation(summary = "Outbox summary", description = "How many jobs exist per type (CHARGE, VERIFY, INITIATE_LINK, WEBHOOK, REFUND, REFUND_WEBHOOK) and "
			+ "status (PENDING, PROCESSING, DONE, SKIPPED, DEAD), how late the oldest due PENDING job of each type is "
			+ "(`oldestDueAgeSeconds`, null when none is due) and the total of DEAD jobs, the ones that need a decision. Takes no "
			+ "parameters and costs a fixed number of database statements.")
	public OutboxSummaryResponse summary() {
		return OutboxSummaryResponse.from(ops.summary());
	}

	@GetMapping("/jobs")
	@RequiresPermission("ops:read")
	@Operation(summary = "List outbox jobs", description = "Paginated list of jobs with their owning transaction (`transactionPublicId`) "
			+ "and tenant (`tenantPublicId`, `tenantName`, `tenantSlug`). The payload and internal ids are never returned and "
			+ "`lastError` is a fixed reason text. Filters are optional and combine with AND: `type`, `status`, `olderThan` (jobs "
			+ "whose next attempt was due at least that many minutes ago: for PENDING jobs how late they are, for DEAD jobs how long "
			+ "ago they last ran) and `transactionPublicId` (an unknown transaction simply matches nothing; the REFUND and REFUND_WEBHOOK jobs belong to the transaction of their refund). Sort by `createdAt`, "
			+ "`updatedAt`, `nextAttemptAt`, `attempts`, `status` or `type`, `asc` or `desc` (default `createdAt,desc`); size 1 to "
			+ "100 (default 20). Invalid input answers 400. A page costs a fixed number of database statements whatever the number "
			+ "of jobs, tenants or transactions.")
	public PageResponse<OutboxJobResponse> list(
			@Parameter(description = "Job type: CHARGE, VERIFY, INITIATE_LINK, WEBHOOK, REFUND or REFUND_WEBHOOK (exact, upper case).")
			@RequestParam(required = false) String type,
			@Parameter(description = "Job status: PENDING, PROCESSING, DONE, SKIPPED or DEAD.")
			@RequestParam(required = false) OutboxStatus status,
			@Parameter(description = "Only jobs whose next attempt was due at least this many minutes ago (a whole number of "
					+ "minutes, 1 or more).") @RequestParam(required = false) Integer olderThan,
			@Parameter(description = "Only the jobs of this transaction (its public id).")
			@RequestParam(required = false) UUID transactionPublicId,
			@Parameter(description = "Zero-based page number.") @RequestParam(defaultValue = "0") int page,
			@Parameter(description = "Page size, 1 to 100.") @RequestParam(defaultValue = "" + OpsPageRequests.DEFAULT_SIZE) int size,
			@Parameter(description = "Sort as `field` or `field,asc|desc`; field is one of createdAt, updatedAt, nextAttemptAt, "
					+ "attempts, status, type.") @RequestParam(defaultValue = OpsPageRequests.DEFAULT_JOB_SORT) String sort) {
		if (type != null && !OutboxOpsService.KNOWN_TYPES.contains(type)) {
			throw new InvalidQueryException("type must be one of " + OutboxOpsService.KNOWN_TYPES);
		}
		if (olderThan != null && olderThan < 1) {
			throw new InvalidQueryException("olderThan must be a whole number of minutes, 1 or more");
		}
		var filter = new OutboxOpsQueries.Filter(type, status,
				olderThan == null ? null : clock.instant().minus(Duration.ofMinutes(olderThan)), transactionPublicId);
		var result = ops.list(filter, OpsPageRequests.jobs(page, size, sort));
		return PageResponse.from(result, result.getContent().stream().map(OutboxJobResponse::from).toList());
	}

	@GetMapping("/jobs/{publicId}")
	@RequiresPermission("ops:read")
	@Operation(summary = "Get an outbox job", description = "One job: type, status, `attempts` and `maxAttempts`, `nextAttemptAt`, "
			+ "`lockedAt`, `deadlineAt`, the fixed `lastError`, and its owning transaction and tenant. No payload, no internal ids. "
			+ "Unknown job: 404.")
	public OutboxJobResponse get(@Parameter(description = JOB_ID) @PathVariable UUID publicId) {
		return OutboxJobResponse.from(ops.detail(publicId));
	}

	@PostMapping("/jobs/{publicId}/retry")
	@RequiresPermission("ops:write")
	@Operation(summary = "Retry a job", description = "Only a PENDING or a DEAD job can be retried: it gets a fresh budget (attempts back "
			+ "to 0, next attempt now, last error cleared) and the worker takes it at the next poll. A job that is PROCESSING, DONE "
			+ "or SKIPPED answers 409, and so does a CHARGE, VERIFY or INITIATE_LINK job whose transaction is already final (a "
			+ "retry could never be useful), each with one fixed reason; nothing changes. Webhook and charge results stay "
			+ "idempotent through the guarded apply paths. If a worker claims the job at the same moment, 409 as well. Every "
			+ "attempt, allowed or refused, writes one audit row (see the audit endpoint) in the same transaction. Returns the job "
			+ "after the retry.")
	public OutboxJobResponse retry(@Parameter(description = JOB_ID) @PathVariable UUID publicId) {
		OpsActionResult result = ops.retry(publicId, PlatformContext.require().publicId());
		if (!result.ok()) {
			throw OpsConflictException.refused(AdminAction.OUTBOX_RETRY, result.result());
		}
		return OutboxJobResponse.from(ops.detail(publicId));
	}

	@PostMapping("/jobs/{publicId}/cancel")
	@RequiresPermission("ops:write")
	@Operation(summary = "Cancel a job", description = "Only a PENDING or a DEAD job can be canceled: it ends SKIPPED (terminal) and is "
			+ "never run again. A job that is PROCESSING, DONE or already SKIPPED answers 409 with one fixed reason; nothing "
			+ "changes. Canceling a charge does not change its transaction. Every attempt, allowed or refused, writes one audit "
			+ "row (see the audit endpoint) in the same transaction. Returns the job after the cancel.")
	public OutboxJobResponse cancel(@Parameter(description = JOB_ID) @PathVariable UUID publicId) {
		OpsActionResult result = ops.cancel(publicId, PlatformContext.require().publicId());
		if (!result.ok()) {
			throw OpsConflictException.refused(AdminAction.OUTBOX_CANCEL, result.result());
		}
		return OutboxJobResponse.from(ops.detail(publicId));
	}
}
