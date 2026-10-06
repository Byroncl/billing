package com.kodicia.billing.apikeys.usecase;

import com.kodicia.billing.apikeys.domain.AllowedIps;
import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.service.ApiKeyService;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class UpdateApiKey {

	private final ApiKeyService apiKeyService;

	public UpdateApiKey(ApiKeyService apiKeyService) {
		this.apiKeyService = apiKeyService;
	}

	/** Partial update: only non-null arguments are applied; the secret can never change. */
	public ApiKey execute(UUID tenantPublicId, UUID publicId, String name, Set<ApiKeyScope> scopes,
			Instant expiresAt, List<String> allowedIps) {
		ApiKey key = apiKeyService.findOrThrow(tenantPublicId, publicId);
		// null = unchanged, empty = remove the restriction; validated before any mutation
		Set<String> normalizedIps = allowedIps == null ? null : AllowedIps.normalize(allowedIps);
		key.update(name, scopes, expiresAt, normalizedIps);
		return apiKeyService.save(key);
	}
}
