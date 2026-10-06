package com.kodicia.billing.configurations.usecase;

import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.configurations.service.TenantSettingsService;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Upsert with full replacement: creates the row lazily, null clears a field. */
@Component
public class PutTenantSettings {

	private final TenantSettingsService service;

	public PutTenantSettings(TenantSettingsService service) {
		this.service = service;
	}

	@Transactional
	public TenantSettings execute(UUID tenantPublicId, String webhookUrl, String notificationEmail) {
		TenantSettings settings = service.find(tenantPublicId)
				.orElseGet(() -> TenantSettings.create(service.resolveTenantId(tenantPublicId)));
		settings.replace(webhookUrl, notificationEmail);
		return service.save(settings);
	}
}
