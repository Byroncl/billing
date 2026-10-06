package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.GatewayInactiveException;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.TenantGatewayService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class EnableTenantGateway {

	private final TenantGatewayService service;

	public EnableTenantGateway(TenantGatewayService service) {
		this.service = service;
	}

	/** Idempotent: no-op when already enabled; a real enablement requires the catalog gateway to be active. */
	public TenantGateway execute(UUID tenantPublicId, UUID publicId) {
		TenantGateway tenantGateway = service.findOrThrow(tenantPublicId, publicId);
		if (tenantGateway.isEnabled()) {
			return tenantGateway;
		}
		if (!tenantGateway.getGateway().isActive()) {
			throw new GatewayInactiveException(tenantGateway.getGateway().getCode());
		}
		tenantGateway.enable();
		return service.save(tenantGateway);
	}
}
