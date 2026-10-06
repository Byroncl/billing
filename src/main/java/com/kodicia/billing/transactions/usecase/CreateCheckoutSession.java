package com.kodicia.billing.transactions.usecase;

import com.kodicia.billing.transactions.dto.CreateCheckoutSessionRequest;
import com.kodicia.billing.transactions.service.CheckoutSessionService;
import org.springframework.stereotype.Component;

@Component
public class CreateCheckoutSession {

	private final CheckoutSessionService service;

	public CreateCheckoutSession(CheckoutSessionService service) {
		this.service = service;
	}

	public CheckoutSessionService.Created execute(Long tenantId, CreateCheckoutSessionRequest request) {
		return service.create(tenantId, request.externalId(), request.amount(), request.description(),
				request.gatewayCode(), request.metadata(), request.effectiveExpiresInSeconds());
	}
}
