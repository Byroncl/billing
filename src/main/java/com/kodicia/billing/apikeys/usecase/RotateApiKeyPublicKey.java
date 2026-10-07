package com.kodicia.billing.apikeys.usecase;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.apikeys.service.ApiKeyService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class RotateApiKeyPublicKey {

	private final ApiKeyService apiKeyService;
	private final ApiKeySecrets secrets;

	public RotateApiKeyPublicKey(ApiKeyService apiKeyService, ApiKeySecrets secrets) {
		this.apiKeyService = apiKeyService;
		this.secrets = secrets;
	}

	/**
	 * Generates a new public key for the key (or the first one, for a key created before V15) and saves it; the secret
	 * and every other setting stay. The key is looked up under its own tenant, so an unknown tenant or key and a key of
	 * another tenant are all "not found".
	 */
	public ApiKey execute(UUID tenantPublicId, UUID publicId) {
		ApiKey key = apiKeyService.findOrThrow(tenantPublicId, publicId);
		key.rotatePublicKey(secrets.generatePublicKey());
		return apiKeyService.save(key);
	}
}
