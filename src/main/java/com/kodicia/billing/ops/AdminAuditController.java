package com.kodicia.billing.ops;

import com.kodicia.billing.shared.PageResponse;
import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin API (platform bearer token, enforced by the platform filter for the whole {@code /api/v1/admin} prefix): the
 * read-only view of the append-only audit trail of staff actions.
 */
@Tag(name = "Admin ops: audit", description = "The append-only trail of what staff did through the admin ops API (read-only).")
@RestController
@RequestMapping("/api/v1/admin/ops/audit")
public class AdminAuditController {

	private final AdminAuditService audit;

	public AdminAuditController(AdminAuditService audit) {
		this.audit = audit;
	}

	@GetMapping
	@RequiresPermission("audit:read")
	@Operation(summary = "List the staff audit trail", description = "Paginated, newest first by default. One entry per audited action, "
			+ "written in the same transaction as its effect and never changed or removed (append-only): `action` "
			+ "(OUTBOX_RETRY, OUTBOX_CANCEL, WEBHOOK_REDELIVER), the target (`targetType` and `targetPublicId`), `resultCode` (OK when "
			+ "it took effect, otherwise the fixed reason it was refused), `occurredAt` and the `actor` as public id and name only. "
			+ "There is no free text, payload or address in an entry. Filters are optional and combine with AND: `action`, "
			+ "`resultCode` (400 when unknown), `platformUserPublicId` (404 when that platform user does not exist) and `occurredFrom` / `occurredTo` (inclusive "
			+ "ISO-8601 instants). Sort by `occurredAt` or `action`, `asc` or `desc` (default `occurredAt,desc`); size 1 to 100 "
			+ "(default 20). Invalid input answers 400. A page costs a fixed number of database statements.")
	@ApiResponse(responseCode = "200", description = "A page of audit entries.")
	@ApiResponse(responseCode = "404", description = "The `platformUserPublicId` filter names a platform user that does not exist.")
	public PageResponse<AuditEntryResponse> list(
			@Parameter(description = "Only this action: OUTBOX_RETRY, OUTBOX_CANCEL, WEBHOOK_REDELIVER, ROLE_CREATE, ROLE_UPDATE, ROLE_DELETE, ROLE_ASSIGN, ROLE_UNASSIGN or REFUND_REQUEST.")
			@RequestParam(required = false) AdminAction action,
			@Parameter(description = "Only entries with this result code: OK, or one of the refusal codes (for example STATE_NOT_ALLOWED, "
					+ "TRANSACTION_FINAL, TRANSACTION_NOT_FINAL, JOB_IN_FLIGHT, RATE_LIMITED, JOB_DONE, JOB_PROCESSING, JOB_SKIPPED, "
					+ "NO_WEBHOOK_JOB, REFUND_NOT_FINAL, TRANSACTION_NOT_APPROVED, CAPABILITY_UNAVAILABLE, PARTIAL_NOT_SUPPORTED, "
					+ "WINDOW_CLOSED, AMOUNT_EXCEEDS_REFUNDABLE). Case-sensitive; an unknown value is a 400.")
			@RequestParam(required = false) AuditResult resultCode,
			@Parameter(description = "Only the actions of this platform user (public id). Unknown user: 404.")
			@RequestParam(required = false) UUID platformUserPublicId,
			@Parameter(description = "At or after this ISO-8601 instant (inclusive).", example = "2026-02-01T05:00:00Z")
			@RequestParam(required = false) Instant occurredFrom,
			@Parameter(description = "At or before this ISO-8601 instant (inclusive).", example = "2026-03-01T05:00:00Z")
			@RequestParam(required = false) Instant occurredTo,
			@Parameter(description = "Zero-based page number.") @RequestParam(defaultValue = "0") int page,
			@Parameter(description = "Page size, 1 to 100.") @RequestParam(defaultValue = "" + OpsPageRequests.DEFAULT_SIZE) int size,
			@Parameter(description = "Sort as `field` or `field,asc|desc`; field is one of occurredAt, action.")
			@RequestParam(defaultValue = OpsPageRequests.DEFAULT_AUDIT_SORT) String sort) {
		var result = audit.list(new AdminAuditQueries.Filter(action, platformUserPublicId, occurredFrom, occurredTo, resultCode),
				OpsPageRequests.audit(page, size, sort));
		return PageResponse.from(result, result.getContent().stream().map(AuditEntryResponse::from).toList());
	}
}
