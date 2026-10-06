package com.kodicia.billing.transactions.usecase;

import com.kodicia.billing.transactions.service.CheckoutSessionService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class GetCheckoutSession {

	private final CheckoutSessionService service;

	public GetCheckoutSession(CheckoutSessionService service) {
		this.service = service;
	}

	/** Merchant read: 404 when the session belongs to another tenant. */
	public CheckoutSessionService.View forTenant(Long tenantId, UUID publicId) {
		return service.get(tenantId, publicId);
	}

	/** Widget read of the already authenticated session. */
	public CheckoutSessionService.View forWidget(Long sessionId) {
		return service.getById(sessionId);
	}
}
