package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.TenantGatewayService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class DisableTenantGateway {

	private final TenantGatewayService service;

	public DisableTenantGateway(TenantGatewayService service) {
		this.service = service;
	}

	/** Idempotent: saves only when the state actually changes. */
	public TenantGateway execute(UUID tenantPublicId, UUID publicId) {
		TenantGateway tenantGateway = service.findOrThrow(tenantPublicId, publicId);
		if (tenantGateway.disable()) {
			service.save(tenantGateway);
		}
		return tenantGateway;
	}
}
