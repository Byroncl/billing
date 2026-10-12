package com.kodicia.billing.ops;

import com.kodicia.billing.auth.PlatformContext;
import com.kodicia.billing.roles.RequiresPermission;
import com.kodicia.billing.shared.PageResponse;
import com.kodicia.billing.transactions.domain.RefundStatus;
import com.kodicia.billing.transactions.dto.AdminRefundFilter;
import com.kodicia.billing.transactions.dto.AdminRefundResponse;
import com.kodicia.billing.transactions.dto.CreateRefundRequest;
import com.kodicia.billing.transactions.dto.TransactionPageRequests;
import com.kodicia.billing.transactions.repository.AdminRefundRow;
import com.kodicia.billing.transactions.service.AdminRefundQueries;
import com.kodicia.billing.transactions.service.IdempotencyKeys;
import com.kodicia.billing.transactions.service.RefundService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin API (platform bearer token, a permission per operation): staff request refunds for any tenant's approved transaction and
 * read the refunds of every tenant. The refund rules are exactly the merchant API's ({@link RefundService}); the request is audited
 * ({@link AdminRefundService}). Nothing here shows an internal id, the requester's id, idempotency data, a token or provider text.
 */
@Tag(name = "Admin refunds", description = "Request and follow the refunds of any tenant (platform staff).")
@RestController
@RequestMapping("/api/v1/admin")
public class AdminRefundController {

	private final AdminRefundService staff;
	private final AdminRefundQueries queries;

	public AdminRefundController(AdminRefundService staff, AdminRefundQueries queries) {
		this.staff = staff;
		this.queries = queries;
	}

	@PostMapping("/transactions/{publicId}/refunds")
	@RequiresPermission("refunds:write")
	@Operation(summary = "Refund a transaction of any tenant", description = "Asks the gateway to give money back for an APPROVED "
			+ "transaction of any tenant, on behalf of the calling platform user. Same rules and same answer as the merchant call "
			+ "(`POST /api/v1/merchant/transactions/{publicId}/refunds`): it only RECORDS the request and answers 202 with the refund "
			+ "in status `REQUESTED`; a background job sends it to the gateway and the refund becomes `COMPLETED` or `FAILED` (read "
			+ "it with `GET /api/v1/admin/refunds/{publicId}`). The `amount` is optional (everything that can still be refunded) and "
			+ "the `reasonCode` is one of `CUSTOMER_REQUEST`, `DUPLICATE`, `FRAUD`, `OTHER`. Gateways that only reverse whole payments "
			+ "refuse a partial amount, and same-day gateways refuse after their cutoff (409, one fixed sentence each); refunds in "
			+ "flight count against the refundable amount. The response is the refund resource plus the tenant and `requestedByKind` "
			+ "`PLATFORM_USER`. Send an optional `Idempotency-Key` to make the call safe to retry: keys are scoped to the calling "
			+ "platform user, so the same key and request from the same user replays the original refund (`Idempotent-Replayed: "
			+ "true`) and another user may use the same string. **Audit:** every ACCEPTED refund writes one `admin_audit_log` row "
			+ "(action `REFUND_REQUEST`, target type TRANSACTION, the refund as related id, result code `OK`) in the same database "
			+ "transaction as the refund, so both commit or roll back together; a replay writes no second row. A request refused "
			+ "with a 409 is audited too, with result code `STATE_NOT_ALLOWED` and no refund. An unknown transaction (404) and "
			+ "invalid input (400, 422) are not audited. Read the trail with `GET /api/v1/admin/ops/audit?action=REFUND_REQUEST`.")
	@ApiResponse(responseCode = "202", description = "Refund recorded (or, with `Idempotent-Replayed: true`, the original refund replayed).",
			headers = @Header(name = IdempotencyKeys.REPLAYED_HEADER, description = "`true` when this is a replay of an earlier request by the same platform user with the same `Idempotency-Key`; absent on the first response.",
					schema = @Schema(type = "string", allowableValues = "true")),
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = AdminRefundResponse.class)))
	@ApiResponse(responseCode = "409", description = "The refund cannot be made now (one fixed sentence each): the transaction is not "
			+ "APPROVED, the gateway does not support refunds for the tenant, the gateway only refunds the whole amount, the gateway's "
			+ "refund window has closed, or the amount exceeds what can still be refunded. Nothing was recorded; the attempt is audited.")
	@ApiResponse(responseCode = "422", description = "The amount is not positive or has more than 2 decimals, or the calling platform "
			+ "user already used the `Idempotency-Key` with a different request.")
	public ResponseEntity<AdminRefundResponse> create(
			@Parameter(description = "Public id of the transaction (any tenant).") @PathVariable UUID publicId,
			@Valid @RequestBody CreateRefundRequest request,
			@Parameter(description = "Optional. Makes the call safe to retry: the same key with the same request from the same platform "
					+ "user returns the ORIGINAL refund with `Idempotent-Replayed: true` and creates nothing new; the same key with a "
					+ "different request is 422. Keys are scoped to the platform user that sends them. 1 to 128 characters of letters, "
					+ "digits, `_` or `-`.",
					schema = @Schema(type = "string", minLength = 1, maxLength = 128, pattern = "^[A-Za-z0-9_-]{1,128}$",
							example = "refund-1042-1")) @RequestHeader(name = IdempotencyKeys.HEADER,
									required = false) String idempotencyKey) {
		RefundService.Created created = staff.create(PlatformContext.require().publicId(), publicId, request.amount(),
				request.reasonCode(), idempotencyKey);
		ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.ACCEPTED);
		if (created.replayed()) {
			response.header(IdempotencyKeys.REPLAYED_HEADER, "true");
		}
		return response.body(AdminRefundResponse.from(queries.get(created.refund().getPublicId())));
	}

	@GetMapping("/refunds")
	@RequiresPermission("refunds:read")
	@Operation(summary = "List the refunds of all tenants", description = "Paginated list of the refunds of every tenant (or of one with "
			+ "`tenantPublicId`; 404 when the tenant does not exist). Each item is the refund resource plus the tenant (`tenantPublicId`, "
			+ "`tenantName`, `tenantSlug`) and `requestedByKind` (`API_KEY`, `TENANT_USER` or `PLATFORM_USER`). Filters are optional and combine with "
			+ "AND; `createdFrom` and `createdTo` are inclusive ISO-8601 instants. Sort by `createdAt`, `amount` or `status`, `asc` or "
			+ "`desc` (default `createdAt,desc`); size 1 to 100 (default 20). Invalid input answers 400. A page costs a fixed number of "
			+ "database statements whatever the number of tenants or refunds.")
	public PageResponse<AdminRefundResponse> list(
			@Parameter(description = "Restrict to this tenant (its public id). Unknown tenant: 404.")
			@RequestParam(required = false) UUID tenantPublicId,
			@Parameter(description = "Filter by status; any of REQUESTED, PROCESSING, COMPLETED, FAILED.")
			@RequestParam(required = false) RefundStatus status,
			@Parameter(description = "Requested at or after this ISO-8601 instant (inclusive).", example = "2026-02-01T05:00:00Z")
			@RequestParam(required = false) Instant createdFrom,
			@Parameter(description = "Requested at or before this ISO-8601 instant (inclusive).", example = "2026-03-01T05:00:00Z")
			@RequestParam(required = false) Instant createdTo,
			@Parameter(description = "Zero-based page number.") @RequestParam(defaultValue = "0") int page,
			@Parameter(description = "Page size, 1 to 100.") @RequestParam(defaultValue = "" + TransactionPageRequests.DEFAULT_SIZE) int size,
			@Parameter(description = "Sort as `field` or `field,asc|desc`; field is one of createdAt, amount, status.")
			@RequestParam(defaultValue = TransactionPageRequests.DEFAULT_SORT) String sort) {
		Page<AdminRefundRow> result = queries.list(tenantPublicId, new AdminRefundFilter(status, createdFrom, createdTo),
				AdminRefundFilter.pageable(page, size, sort));
		return PageResponse.from(result, result.getContent().stream().map(AdminRefundResponse::from).toList());
	}

	@GetMapping("/refunds/{publicId}")
	@RequiresPermission("refunds:read")
	@Operation(summary = "Get a refund of any tenant", description = "One refund with its tenant and the kind of requester. An unknown "
			+ "refund is a 404.")
	public AdminRefundResponse get(@Parameter(description = "Public id of the refund (any tenant).") @PathVariable UUID publicId) {
		return AdminRefundResponse.from(queries.get(publicId));
	}
}
