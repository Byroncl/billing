package com.kodicia.billing.tenantportal;

import com.kodicia.billing.auth.TenantContext;
import com.kodicia.billing.auth.TenantPrincipal;
import com.kodicia.billing.roles.RequiresPermission;
import com.kodicia.billing.transactions.domain.RequesterKind;
import com.kodicia.billing.transactions.dto.CreateRefundRequest;
import com.kodicia.billing.transactions.dto.RefundResponse;
import com.kodicia.billing.transactions.service.IdempotencyKeys;
import com.kodicia.billing.transactions.service.RefundQueries;
import com.kodicia.billing.transactions.service.RefundService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tenant portal refunds (tenant bearer token, TENANT permissions {@code refunds:write} and {@code refunds:read}): the SAME rules,
 * service and resource as the merchant API ({@link RefundService}, {@link RefundResponse}), with the tenant USER as requester
 * ({@link RequesterKind#TENANT_USER}). The tenant always comes from {@code TenantContext.require().tenantId()}, the tenant of the
 * live user row: no handler takes a tenant id from the path, a query parameter or a body, and another tenant's transaction or
 * refund is a 404 with the body of a missing one. Nothing here shows an internal id, the requester, a token or a provider answer.
 */
@Tag(name = "Refunds", description = "Refund an approved transaction of the tenant and follow the refund.")
@RestController
@RequestMapping("/api/v1/tenant")
public class TenantRefundController {

	private static final String TRANSACTION_ID = "Public id of the transaction.";

	private final RefundService service;
	private final RefundQueries queries;

	public TenantRefundController(RefundService service, RefundQueries queries) {
		this.service = service;
		this.queries = queries;
	}

	@RequiresPermission("refunds:write")
	@PostMapping("/transactions/{publicId}/refunds")
	@Operation(summary = "Refund a transaction", description = "Asks the gateway to give money back for an APPROVED transaction of "
			+ "the caller's own tenant, on behalf of the calling tenant user. Same rules and same answer as the merchant call "
			+ "(`POST /api/v1/merchant/transactions/{publicId}/refunds`): it only RECORDS the request and answers 202 with the refund "
			+ "in status `REQUESTED`; a background job sends it to the gateway and the refund then becomes `COMPLETED` or `FAILED` "
			+ "(read it with `GET /api/v1/tenant/refunds/{publicId}`). The `amount` is optional (everything that can still be "
			+ "refunded) and the `reasonCode` is one of `CUSTOMER_REQUEST`, `DUPLICATE`, `FRAUD`, `OTHER`. Gateways that only reverse "
			+ "whole payments refuse a partial amount, and same-day gateways refuse after their cutoff (409, one fixed sentence "
			+ "each); refunds in flight count against the refundable amount, so concurrent requests can never refund more than the "
			+ "transaction holds. Send an optional `Idempotency-Key` to make the call safe to retry: keys are scoped to the calling "
			+ "tenant user. When the tenant is momentarily busy the answer is a 503 and nothing was recorded: retry. Another "
			+ "tenant's transaction is a 404.")
	@ApiResponse(responseCode = "202", description = "Refund recorded (or, with `Idempotent-Replayed: true`, the original refund replayed).",
			headers = @Header(name = IdempotencyKeys.REPLAYED_HEADER, description = "`true` when this is a replay of an earlier request by the same tenant user with the same `Idempotency-Key`; absent on the first response.",
					schema = @Schema(type = "string", allowableValues = "true")),
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = RefundResponse.class)))
	@ApiResponse(responseCode = "409", description = "The refund cannot be made now (one fixed sentence each): the transaction is not "
			+ "APPROVED, the gateway does not support refunds for this tenant, the gateway only refunds the whole amount, the "
			+ "gateway's refund window for this transaction has closed, or the amount exceeds what can still be refunded. "
			+ "Nothing was recorded.")
	@ApiResponse(responseCode = "422", description = "The amount is not positive or has more than 2 decimals, or the calling tenant "
			+ "user already used the `Idempotency-Key` with a different request.")
	public ResponseEntity<RefundResponse> create(
			@Parameter(description = TRANSACTION_ID) @PathVariable UUID publicId, @Valid @RequestBody CreateRefundRequest request,
			@Parameter(description = "Optional. Makes the call safe to retry: the same key with the same request from the same tenant "
					+ "user returns the ORIGINAL refund (whatever its status by now) with the response header `Idempotent-Replayed: "
					+ "true` and creates nothing new; the same key with a different request is 422. Keys are scoped to the tenant "
					+ "user that sends them. 1 to 128 characters of letters, digits, `_` or `-`.",
					schema = @Schema(type = "string", minLength = 1, maxLength = 128, pattern = "^[A-Za-z0-9_-]{1,128}$",
							example = "refund-1042-1")) @RequestHeader(name = IdempotencyKeys.HEADER,
									required = false) String idempotencyKey) {
		TenantPrincipal principal = TenantContext.require();
		RefundService.Created created = service.create(new RefundService.CreateRefund(principal.tenantId(), publicId,
				request.amount(), request.reasonCode(), RequesterKind.TENANT_USER, principal.userId(), idempotencyKey));
		ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.ACCEPTED);
		if (created.replayed()) {
			response.header(IdempotencyKeys.REPLAYED_HEADER, "true");
		}
		return response.body(RefundResponse.from(created.refund(), created.transactionPublicId()));
	}

	@RequiresPermission("refunds:read")
	@GetMapping("/transactions/{publicId}/refunds")
	@Operation(summary = "List the refunds of a transaction", description = "Every refund requested for the transaction (by any "
			+ "requester of the tenant: a portal user or an API key), oldest first, in any status. The answer is not paginated. "
			+ "Another tenant's transaction is a 404.")
	public List<RefundResponse> list(@Parameter(description = TRANSACTION_ID) @PathVariable UUID publicId) {
		Long tenantId = TenantContext.require().tenantId();
		return queries.ofTransaction(tenantId, publicId).stream()
				.map(view -> RefundResponse.from(view.refund(), view.transactionPublicId())).toList();
	}

	@RequiresPermission("refunds:read")
	@GetMapping("/refunds/{publicId}")
	@Operation(summary = "Get a refund", description = "One refund of the caller's own tenant. Another tenant's refund is a 404.")
	public RefundResponse get(@Parameter(description = "Public id of the refund.") @PathVariable UUID publicId) {
		Long tenantId = TenantContext.require().tenantId();
		RefundQueries.RefundView view = queries.get(tenantId, publicId);
		return RefundResponse.from(view.refund(), view.transactionPublicId());
	}
}
