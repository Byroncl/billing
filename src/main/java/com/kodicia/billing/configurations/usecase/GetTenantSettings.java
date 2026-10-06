package com.kodicia.billing.configurations.usecase;

import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.configurations.service.TenantSettingsService;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class GetTenantSettings {

	private final TenantSettingsService service;

	public GetTenantSettings(TenantSettingsService service) {
		this.service = service;
	}

	public Optional<TenantSettings> execute(UUID tenantPublicId) {
		return service.find(tenantPublicId);
	}
}
