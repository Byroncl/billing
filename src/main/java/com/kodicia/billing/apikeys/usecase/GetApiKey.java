package com.kodicia.billing.apikeys.usecase;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.service.ApiKeyService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class GetApiKey {

	private final ApiKeyService apiKeyService;

	public GetApiKey(ApiKeyService apiKeyService) {
		this.apiKeyService = apiKeyService;
	}

	public ApiKey execute(UUID tenantPublicId, UUID publicId) {
		return apiKeyService.findOrThrow(tenantPublicId, publicId);
	}
}
