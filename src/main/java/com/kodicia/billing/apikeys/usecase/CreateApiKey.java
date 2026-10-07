package com.kodicia.billing.apikeys.usecase;

import com.kodicia.billing.apikeys.domain.AllowedIps;
import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.domain.CreatedApiKey;
import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.apikeys.service.ApiKeyService;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class CreateApiKey {

	private final ApiKeyService apiKeyService;
	private final ApiKeySecrets secrets;

	public CreateApiKey(ApiKeyService apiKeyService, ApiKeySecrets secrets) {
		this.apiKeyService = apiKeyService;
		this.secrets = secrets;
	}

	/**
	 * Creates an active key under the tenant (404 if unknown); only the secret's hash is persisted. Every new key gets a
	 * public key too (a collision, 2^-144, would surface as a unique violation: not worth a retry loop).
	 */
	public CreatedApiKey execute(UUID tenantPublicId, String name, Set<ApiKeyScope> scopes, Instant expiresAt,
			List<String> allowedIps) {
		Long tenantId = apiKeyService.resolveTenantId(tenantPublicId);
		Set<String> normalizedIps = AllowedIps.normalize(allowedIps);
		ApiKeySecrets.GeneratedSecret generated = secrets.generate();
		ApiKey saved = apiKeyService.save(ApiKey.create(tenantId, name, scopes, expiresAt, generated.prefix(),
				generated.hash(), normalizedIps, secrets.generatePublicKey()));
		return new CreatedApiKey(saved, generated.secret());
	}
}
