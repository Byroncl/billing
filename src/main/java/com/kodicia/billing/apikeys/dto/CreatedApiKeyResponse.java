package com.kodicia.billing.apikeys.dto;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.domain.CreatedApiKey;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Create response: the only place the plain {@code secret} is ever returned. */
public record CreatedApiKeyResponse(UUID publicId, UUID tenantPublicId, String name, String keyPrefix,
		@Schema(description = ApiKeyResponse.PUBLIC_KEY_DESCRIPTION, example = "kod_pk_EXAMPLE0123456789abcdef") String publicKey,
		String secret, List<ApiKeyScope> scopes, List<String> allowedIps, boolean active, Instant expiresAt, Instant lastUsedAt,
		Instant createdAt, Instant updatedAt, Long version) {

	public static CreatedApiKeyResponse from(UUID tenantPublicId, CreatedApiKey created) {
		var k = created.apiKey();
		return new CreatedApiKeyResponse(k.getPublicId(), tenantPublicId, k.getName(), k.getKeyPrefix(),
				k.getPublicKey(), created.secret(), ApiKeyResponse.sorted(k), List.copyOf(k.getAllowedIps()), k.isActive(), k.getExpiresAt(), k.getLastUsedAt(),
				k.getCreatedAt(), k.getUpdatedAt(), k.getVersion());
	}

	/** Never print the secret. */
	@Override
	public String toString() {
		return "CreatedApiKeyResponse[publicId=" + publicId + ", name=" + name + "]";
	}
}
