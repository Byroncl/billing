package com.kodicia.billing.transactions.usecase;

import com.kodicia.billing.transactions.dto.CreateCheckoutSessionRequest;
import com.kodicia.billing.transactions.service.CheckoutSessionService;
import com.kodicia.billing.transactions.service.IdempotencyKeys;
import com.kodicia.billing.transactions.service.IdempotentCheckoutSessions;
import org.springframework.stereotype.Component;

@Component
public class CreateCheckoutSession {

	private final CheckoutSessionService service;
	private final IdempotentCheckoutSessions idempotent;

	public CreateCheckoutSession(CheckoutSessionService service, IdempotentCheckoutSessions idempotent) {
		this.service = service;
		this.idempotent = idempotent;
	}

	public CheckoutSessionService.Created execute(Long tenantId, Long apiKeyId, CreateCheckoutSessionRequest request) {
		return service.create(tenantId, apiKeyId, request.externalId(), request.amount(), request.description(),
				request.gatewayCode(), request.metadata(), request.effectiveExpiresInSeconds());
	}

	/**
	 * Without a key: the plain creation. With an {@code Idempotency-Key} (validated here): create once per
	 * (tenant, key) and replay the original result afterwards.
	 */
	public IdempotentCheckoutSessions.Result execute(Long tenantId, Long apiKeyId, CreateCheckoutSessionRequest request,
			String idempotencyKey) {
		if (idempotencyKey == null) {
			return new IdempotentCheckoutSessions.Result(execute(tenantId, apiKeyId, request), false);
		}
		return idempotent.createOrReplay(tenantId, apiKeyId, IdempotencyKeys.validate(idempotencyKey), request);
	}
}
