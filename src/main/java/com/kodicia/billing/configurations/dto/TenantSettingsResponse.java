package com.kodicia.billing.configurations.dto;

import com.kodicia.billing.configurations.domain.TenantSettings;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * API view of tenant settings; never exposes numeric ids. updatedAt/version are null when nothing is stored yet;
 * allowedOrigins is always an array (sorted, normalized), empty when none. The webhook signing secret is never
 * returned here, only whether one is configured.
 */
public record TenantSettingsResponse(UUID tenantPublicId, String webhookUrl, String notificationEmail,
		List<String> allowedOrigins, Instant updatedAt, Long version, boolean webhookSecretConfigured) {

	public static TenantSettingsResponse from(UUID tenantPublicId, Optional<TenantSettings> settings) {
		return settings
				.map(s -> new TenantSettingsResponse(tenantPublicId, s.getWebhookUrl(), s.getNotificationEmail(),
						List.copyOf(s.getAllowedOrigins()), s.getUpdatedAt(), s.getVersion(),
						s.isWebhookSecretConfigured()))
				.orElseGet(() -> new TenantSettingsResponse(tenantPublicId, null, null, List.of(), null, null,
						false));
	}
}
