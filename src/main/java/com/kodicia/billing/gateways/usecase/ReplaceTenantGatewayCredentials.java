package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.GatewayCapabilitySource;
import com.kodicia.billing.gateways.service.GatewayCredentialsValidator;
import com.kodicia.billing.gateways.service.TenantGatewayService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Partial update of a tenant gateway: its credentials, its disabled capabilities, or both. */
@Component
public class ReplaceTenantGatewayCredentials {

	private final TenantGatewayService service;
	private final GatewayCredentialsValidator credentialsValidator;
	private final GatewayCapabilitySource capabilities;

	@Autowired
	public ReplaceTenantGatewayCredentials(TenantGatewayService service,
			GatewayCredentialsValidator credentialsValidator, GatewayCapabilitySource capabilities) {
		this.service = service;
		this.credentialsValidator = credentialsValidator;
		this.capabilities = capabilities;
	}

	/** Without a capability source: no adapter is known, so no capability can be disabled. */
	public ReplaceTenantGatewayCredentials(TenantGatewayService service,
			GatewayCredentialsValidator credentialsValidator) {
		this(service, credentialsValidator, GatewayCapabilitySource.NONE);
	}

	/** Replaces the credentials with newly encrypted ones. */
	public TenantGateway execute(UUID tenantPublicId, UUID publicId, Map<String, Object> credentials) {
		return execute(tenantPublicId, publicId, credentials, null);
	}

	/**
	 * Replaces the credentials when given and the WHOLE set of disabled capabilities when given (an empty list clears
	 * it). Everything is validated before anything changes.
	 *
	 * @throws IllegalArgumentException when both are null (nothing to change)
	 * @throws com.kodicia.billing.gateways.domain.InvalidDisabledCapabilitiesException for an unknown or unsupported name
	 */
	public TenantGateway execute(UUID tenantPublicId, UUID publicId, Map<String, Object> credentials,
			List<String> disabledCapabilities) {
		if (credentials == null && disabledCapabilities == null) {
			throw new IllegalArgumentException("Nothing to change: send credentials, disabledCapabilities or both");
		}
		TenantGateway tenantGateway = service.findOrThrow(tenantPublicId, publicId);
		String code = tenantGateway.getGateway().getCode();
		if (credentials != null) {
			credentialsValidator.validate(code, credentials);
		}
		var disabled = disabledCapabilities == null ? null : capabilities.validateDisabled(code, disabledCapabilities);
		if (credentials != null) {
			tenantGateway.replaceCredentials(service.encrypt(credentials));
		}
		if (disabled != null) {
			tenantGateway.replaceDisabledCapabilities(disabled);
		}
		return service.save(tenantGateway);
	}
}
