package com.kodicia.billing.transactions.controller;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.MerchantContext;
import com.kodicia.billing.auth.MerchantPrincipal;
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
 * Merchant API (X-API-Key): ask for a refund of one of the tenant's approved transactions and read the tenant's refunds. The tenant
 * always comes from the authenticated key; a transaction or refund of another tenant is a 404. Nothing here shows an internal id,
 * a tenant id, the requester, a token or a provider answer.
 */
@Tag(name = "Refunds", description = "Refund an approved transaction through its gateway and follow the refund.")
@RestController
@RequestMapping("/api/v1/merchant")
public class MerchantRefundController {

	private static final String TRANSACTION_ID = "Public id of the transaction.";

	private final RefundService service;
	private final RefundQueries queries;

	public MerchantRefundController(RefundService service, RefundQueries queries) {
		this.service = service;
		this.queries = queries;
	}

	@PostMapping("/transactions/{publicId}/refunds")
	@Operation(summary = "Refund a transaction", description = "Requires the `refunds:write` scope, which is never granted to "
			+ "existing keys: add it to the key that should be allowed to do this. Asks the gateway to give money back for an "
			+ "APPROVED transaction of the tenant. The call only RECORDS the request and answers 202 with the refund in status "
			+ "`REQUESTED`: a background job sends it to the gateway, and the refund then becomes `COMPLETED` or `FAILED` "
			+ "(read it with `GET /refunds/{publicId}`, or receive the `refund.completed` or `refund.failed` webhook). The "
			+ "`amount` is optional (everything that can still be refunded) and the `reasonCode` is one of "
			+ "`CUSTOMER_REQUEST`, `DUPLICATE`, `FRAUD`, `OTHER`. The transaction keeps its status; its `refundedAmount` grows "
			+ "when the refund completes. What can be refunded depends on the gateway: some only reverse a whole payment "
			+ "(a partial amount is a 409), and some only on the day of the payment (after their cutoff the answer is a 409). "
			+ "Refunds that are still in flight count against the refundable amount, so concurrent requests can never refund "
			+ "more than the transaction holds. A COMPLETED refund gives its amount back to the tenant's monthly amount limit but "
			+ "not to its monthly transaction count. Send an optional `Idempotency-Key` to make the call safe to retry. When "
			+ "the tenant is momentarily busy the answer is a 503 and nothing was recorded: retry. Another tenant's transaction "
			+ "is a 404.")
	@ApiResponse(responseCode = "202", description = "Refund recorded (or, with `Idempotent-Replayed: true`, the original refund replayed).",
			headers = @Header(name = IdempotencyKeys.REPLAYED_HEADER, description = "`true` when this is a replay of an earlier request with the same `Idempotency-Key`; absent on the first response.",
					schema = @Schema(type = "string", allowableValues = "true")),
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = RefundResponse.class)))
	@ApiResponse(responseCode = "409", description = "The refund cannot be made now (one fixed sentence each): the transaction is not "
			+ "APPROVED, the gateway does not support refunds for this tenant, the gateway only refunds the whole amount, the "
			+ "gateway's refund window for this transaction has closed, or the amount exceeds what can still be refunded. "
			+ "Nothing was recorded.")
	@ApiResponse(responseCode = "422", description = "The amount is not positive or has more than 2 decimals, or the same API key "
			+ "already used the `Idempotency-Key` with a different request.")
	public ResponseEntity<RefundResponse> create(
			@Parameter(description = TRANSACTION_ID) @PathVariable UUID publicId, @Valid @RequestBody CreateRefundRequest request,
			@Parameter(description = "Optional. Makes the call safe to retry: the same key with the same request returns the ORIGINAL "
					+ "refund (whatever its status by now) with the response header `Idempotent-Replayed: true` and creates nothing "
					+ "new; the same key with a different request is 422. Keys are scoped to the API key that sends them. "
					+ "1 to 128 characters of letters, digits, `_` or `-`.",
					schema = @Schema(type = "string", minLength = 1, maxLength = 128, pattern = "^[A-Za-z0-9_-]{1,128}$",
							example = "refund-1042-1")) @RequestHeader(name = IdempotencyKeys.HEADER,
									required = false) String idempotencyKey) {
		MerchantPrincipal principal = MerchantContext.requireScope(ApiKeyScope.REFUNDS_WRITE);
		RefundService.Created created = service.create(new RefundService.CreateRefund(principal.tenantId(), publicId,
				request.amount(), request.reasonCode(), RequesterKind.API_KEY, principal.apiKeyId(), idempotencyKey));
		ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.ACCEPTED);
		if (created.replayed()) {
			response.header(IdempotencyKeys.REPLAYED_HEADER, "true");
		}
		return response.body(RefundResponse.from(created.refund(), created.transactionPublicId()));
	}

	@GetMapping("/transactions/{publicId}/refunds")
	@Operation(summary = "List the refunds of a transaction", description = "Requires the `refunds:read` scope, which is never granted "
			+ "to existing keys. Every refund requested for the transaction, oldest first, in any status. The answer is not "
			+ "paginated. Another tenant's transaction is a 404.")
	public List<RefundResponse> list(@Parameter(description = TRANSACTION_ID) @PathVariable UUID publicId) {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.REFUNDS_READ).tenantId();
		return queries.ofTransaction(tenantId, publicId).stream()
				.map(view -> RefundResponse.from(view.refund(), view.transactionPublicId())).toList();
	}

	@GetMapping("/refunds/{publicId}")
	@Operation(summary = "Get a refund", description = "Requires the `refunds:read` scope, which is never granted to existing keys. "
			+ "Another tenant's refund is a 404.")
	public RefundResponse get(@Parameter(description = "Public id of the refund.") @PathVariable UUID publicId) {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.REFUNDS_READ).tenantId();
		RefundQueries.RefundView view = queries.get(tenantId, publicId);
		return RefundResponse.from(view.refund(), view.transactionPublicId());
	}
}
