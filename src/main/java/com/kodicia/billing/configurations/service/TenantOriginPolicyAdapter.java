package com.kodicia.billing.configurations.service;

import com.kodicia.billing.auth.CheckoutOriginPolicy;
import com.kodicia.billing.configurations.domain.AllowedOrigins;
import com.kodicia.billing.configurations.repository.TenantSettingsRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Implements the auth module's port from the tenant settings allowlist (no settings or no origins: nothing allowed). */
@Component
public class TenantOriginPolicyAdapter implements CheckoutOriginPolicy {

	private final TenantSettingsRepository settings;

	public TenantOriginPolicyAdapter(TenantSettingsRepository settings) {
		this.settings = settings;
	}

	@Override
	@Transactional(readOnly = true)
	public boolean isAllowed(Long tenantId, String origin) {
		return settings.findByTenantId(tenantId).map(s -> AllowedOrigins.matches(s.getAllowedOrigins(), origin))
				.orElse(false);
	}
}
