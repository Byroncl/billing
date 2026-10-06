package com.kodicia.billing.apikeys.usecase;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.service.ApiKeyService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class DeactivateApiKey {

	private final ApiKeyService apiKeyService;

	public DeactivateApiKey(ApiKeyService apiKeyService) {
		this.apiKeyService = apiKeyService;
	}

	/** Idempotent: saves only when the state actually changes. */
	public ApiKey execute(UUID tenantPublicId, UUID publicId) {
		ApiKey key = apiKeyService.findOrThrow(tenantPublicId, publicId);
		if (key.deactivate()) {
			apiKeyService.save(key);
		}
		return key;
	}
}
