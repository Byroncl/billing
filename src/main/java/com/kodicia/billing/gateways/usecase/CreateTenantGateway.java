package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayInactiveException;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.GatewayCapabilitySource;
import com.kodicia.billing.gateways.service.GatewayCredentialsValidator;
import com.kodicia.billing.gateways.service.TenantGatewayService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class CreateTenantGateway {

	private final TenantGatewayService service;
	private final GatewayCredentialsValidator credentialsValidator;
	private final GatewayCapabilitySource capabilities;

	@Autowired
	public CreateTenantGateway(TenantGatewayService service, GatewayCredentialsValidator credentialsValidator,
			GatewayCapabilitySource capabilities) {
		this.service = service;
		this.credentialsValidator = credentialsValidator;
		this.capabilities = capabilities;
	}

	/** Without a capability source: no adapter is known, so no capability can be disabled. */
	public CreateTenantGateway(TenantGatewayService service, GatewayCredentialsValidator credentialsValidator) {
		this(service, credentialsValidator, GatewayCapabilitySource.NONE);
	}

	/**
	 * Enables a catalog gateway for the tenant (404 if tenant or gateway unknown). Rejects an inactive catalog
	 * gateway and an already enabled (tenant, gateway) pair; credentials are stored encrypted.
	 */
	public TenantGateway execute(UUID tenantPublicId, UUID gatewayPublicId, Map<String, Object> credentials) {
		return execute(tenantPublicId, gatewayPublicId, credentials, null);
	}

	/**
	 * Like the three-argument form, also storing the capabilities the tenant switches off. They are validated against
	 * what the gateway's adapter supports BEFORE anything is stored; null or empty means no restriction.
	 *
	 * @throws com.kodicia.billing.gateways.domain.InvalidDisabledCapabilitiesException for an unknown or unsupported name
	 */
	public TenantGateway execute(UUID tenantPublicId, UUID gatewayPublicId, Map<String, Object> credentials,
			List<String> disabledCapabilities) {
		Long tenantId = service.resolveTenantId(tenantPublicId);
		Gateway gateway = service.findGatewayOrThrow(gatewayPublicId);
		if (!gateway.isActive()) {
			throw new GatewayInactiveException(gateway.getCode());
		}
		service.assertNotEnabled(tenantId, gateway);
		credentialsValidator.validate(gateway.getCode(), credentials);
		Set<Capability> disabled = disabledCapabilities == null ? Set.of()
				: capabilities.validateDisabled(gateway.getCode(), disabledCapabilities);
		TenantGateway created = TenantGateway.create(tenantId, gateway, service.encrypt(credentials));
		created.replaceDisabledCapabilities(disabled);
		return service.save(created);
	}
}
