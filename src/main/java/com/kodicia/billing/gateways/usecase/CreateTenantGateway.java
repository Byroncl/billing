package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayInactiveException;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.GatewayCredentialsValidator;
import com.kodicia.billing.gateways.service.TenantGatewayService;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class CreateTenantGateway {

	private final TenantGatewayService service;

	public CreateTenantGateway(TenantGatewayService service) {
		this.service = service;
	}

	/**
	 * Enables a catalog gateway for the tenant (404 if tenant or gateway unknown). Rejects an inactive catalog
	 * gateway and an already enabled (tenant, gateway) pair; credentials are stored encrypted.
	 */
	public TenantGateway execute(UUID tenantPublicId, UUID gatewayPublicId, Map<String, Object> credentials) {
		Long tenantId = service.resolveTenantId(tenantPublicId);
		Gateway gateway = service.findGatewayOrThrow(gatewayPublicId);
		if (!gateway.isActive()) {
			throw new GatewayInactiveException(gateway.getCode());
		}
		service.assertNotEnabled(tenantId, gateway);
		GatewayCredentialsValidator.validate(gateway.getCode(), credentials);
		return service.save(TenantGateway.create(tenantId, gateway, service.encrypt(credentials)));
	}
}
