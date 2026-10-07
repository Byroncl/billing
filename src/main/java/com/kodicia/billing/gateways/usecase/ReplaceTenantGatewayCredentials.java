package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.GatewayCredentialsValidator;
import com.kodicia.billing.gateways.service.TenantGatewayService;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class ReplaceTenantGatewayCredentials {

	private final TenantGatewayService service;
	private final GatewayCredentialsValidator credentialsValidator;

	public ReplaceTenantGatewayCredentials(TenantGatewayService service,
			GatewayCredentialsValidator credentialsValidator) {
		this.service = service;
		this.credentialsValidator = credentialsValidator;
	}

	/** Replaces the credentials with newly encrypted ones. */
	public TenantGateway execute(UUID tenantPublicId, UUID publicId, Map<String, Object> credentials) {
		TenantGateway tenantGateway = service.findOrThrow(tenantPublicId, publicId);
		credentialsValidator.validate(tenantGateway.getGateway().getCode(), credentials);
		tenantGateway.replaceCredentials(service.encrypt(credentials));
		return service.save(tenantGateway);
	}
}
