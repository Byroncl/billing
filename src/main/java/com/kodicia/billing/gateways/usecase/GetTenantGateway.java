package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.TenantGatewayService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class GetTenantGateway {

	private final TenantGatewayService service;

	public GetTenantGateway(TenantGatewayService service) {
		this.service = service;
	}

	public TenantGateway execute(UUID tenantPublicId, UUID publicId) {
		return service.findOrThrow(tenantPublicId, publicId);
	}
}
