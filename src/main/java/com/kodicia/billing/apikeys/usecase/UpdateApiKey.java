package com.kodicia.billing.apikeys.usecase;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.service.ApiKeyService;
import java.time.Instant;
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
			Instant expiresAt) {
		ApiKey key = apiKeyService.findOrThrow(tenantPublicId, publicId);
		key.update(name, scopes, expiresAt);
		return apiKeyService.save(key);
	}
}
