package com.kodicia.billing.transactions.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.MerchantContext;
import com.kodicia.billing.auth.MerchantPrincipal;
import com.kodicia.billing.transactions.dto.CheckoutSessionResponse;
import com.kodicia.billing.transactions.dto.CreateCheckoutSessionRequest;
import com.kodicia.billing.transactions.dto.CreatedCheckoutSessionResponse;
import com.kodicia.billing.transactions.service.CheckoutSessionService;
import com.kodicia.billing.transactions.service.IdempotencyKeys;
import com.kodicia.billing.transactions.service.IdempotentCheckoutSessions;
import com.kodicia.billing.transactions.usecase.CreateCheckoutSession;
import com.kodicia.billing.transactions.usecase.GetCheckoutSession;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.Clock;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Merchant API (X-API-Key): the tenant always comes from the authenticated key. */
@Tag(name = "Checkout sessions", description = "Create a checkout session for a customer and read its state.")
@RestController
@RequestMapping("/api/v1/merchant/checkout-sessions")
public class MerchantCheckoutSessionController {

	private final CreateCheckoutSession createCheckoutSession;
	private final GetCheckoutSession getCheckoutSession;
	private final Clock clock;

	public MerchantCheckoutSessionController(CreateCheckoutSession createCheckoutSession,
			GetCheckoutSession getCheckoutSession, Clock clock) {
		this.createCheckoutSession = createCheckoutSession;
		this.getCheckoutSession = getCheckoutSession;
		this.clock = clock;
	}

	@PostMapping
	@Operation(summary = "Create a checkout session",
			description = "Send an optional `Idempotency-Key` header to make the call safe to retry. Idempotency is scoped per API key.")
	@ApiResponse(responseCode = "201", description = "Session created (or, with `Idempotent-Replayed: true`, the original response replayed).",
			headers = @Header(name = IdempotencyKeys.REPLAYED_HEADER, description = "`true` when this is a replay of an earlier request with the same `Idempotency-Key`; absent on the first response.",
					schema = @Schema(type = "string", allowableValues = "true")),
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = CreatedCheckoutSessionResponse.class)))
	public ResponseEntity<CreatedCheckoutSessionResponse> create(@Valid @RequestBody CreateCheckoutSessionRequest request,
			@Parameter(description = "Optional. Makes the call safe to retry: the same key with the same body within 24 hours "
					+ "returns the ORIGINAL response (same status and the original `token`) with the response header "
					+ "`Idempotent-Replayed: true`; the same key with a different body is 422; the same key while the first "
					+ "request is still being processed is 409 (retry shortly). Keys are scoped to the API key that sends them: another API key of your tenant can use the same string for its own, independent session. "
					+ "1 to 128 characters of letters, digits, `_` or `-`.",
					schema = @Schema(type = "string", minLength = 1, maxLength = 128, pattern = "^[A-Za-z0-9_-]{1,128}$",
							example = "order-1042-attempt-1")) @RequestHeader(name = IdempotencyKeys.HEADER,
									required = false) String idempotencyKey) {
		MerchantPrincipal principal = MerchantContext.requireScope(ApiKeyScope.TRANSACTIONS_CREATE);
		// The session remembers the authenticated key: the widget must later present THAT key's public key.
		IdempotentCheckoutSessions.Result result = createCheckoutSession.execute(principal.tenantId(),
				principal.apiKeyId(), request, idempotencyKey);
		CheckoutSessionService.Created created = result.created();
		CreatedCheckoutSessionResponse body = CreatedCheckoutSessionResponse.from(created.session(),
				created.gateway().getGateway().getCode(), created.token());
		ResponseEntity.BodyBuilder response = ResponseEntity
				.created(URI.create("/api/v1/merchant/checkout-sessions/" + body.publicId()));
		if (result.replayed()) {
			response.header(IdempotencyKeys.REPLAYED_HEADER, "true");
			body = body.asOriginal();
		}
		return response.body(body);
	}

	@GetMapping("/{publicId}")
	@Operation(summary = "Get a checkout session")
	public CheckoutSessionResponse get(@PathVariable UUID publicId) {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.TRANSACTIONS_READ).tenantId();
		CheckoutSessionService.View view = getCheckoutSession.forTenant(tenantId, publicId);
		return CheckoutSessionResponse.from(view.session(), view.gateway().getGateway().getCode(), clock.instant());
	}
}
