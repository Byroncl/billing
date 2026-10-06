package com.kodicia.billing.transactions.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.MerchantContext;
import com.kodicia.billing.transactions.dto.CheckoutSessionResponse;
import com.kodicia.billing.transactions.dto.CreateCheckoutSessionRequest;
import com.kodicia.billing.transactions.dto.CreatedCheckoutSessionResponse;
import com.kodicia.billing.transactions.service.CheckoutSessionService;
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
	@Operation(summary = "Create a checkout session")
	public ResponseEntity<CreatedCheckoutSessionResponse> create(@Valid @RequestBody CreateCheckoutSessionRequest request) {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.TRANSACTIONS_CREATE).tenantId();
		CheckoutSessionService.Created created = createCheckoutSession.execute(tenantId, request);
		CreatedCheckoutSessionResponse body = CreatedCheckoutSessionResponse.from(created.session(),
				created.gateway().getGateway().getCode(), created.token());
		return ResponseEntity.created(URI.create("/api/v1/merchant/checkout-sessions/" + body.publicId())).body(body);
	}

	@GetMapping("/{publicId}")
	@Operation(summary = "Get a checkout session")
	public CheckoutSessionResponse get(@PathVariable UUID publicId) {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.TRANSACTIONS_READ).tenantId();
		CheckoutSessionService.View view = getCheckoutSession.forTenant(tenantId, publicId);
		return CheckoutSessionResponse.from(view.session(), view.gateway().getGateway().getCode(), clock.instant());
	}
}
