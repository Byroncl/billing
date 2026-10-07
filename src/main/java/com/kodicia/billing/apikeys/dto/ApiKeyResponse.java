package com.kodicia.billing.apikeys.dto;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** API view of a key. Never exposes the hash, the secret or the internal numeric ids. */
public record ApiKeyResponse(UUID publicId, UUID tenantPublicId, String name, String keyPrefix,
		@Schema(description = ApiKeyResponse.PUBLIC_KEY_DESCRIPTION, example = "kod_pk_EXAMPLE0123456789abcdef") String publicKey,
		List<ApiKeyScope> scopes, List<String> allowedIps, boolean active, Instant expiresAt, Instant lastUsedAt,
		Instant createdAt, Instant updatedAt, Long version) {

	/** Shared by the read and create models. */
	public static final String PUBLIC_KEY_DESCRIPTION = "Public (publishable) key, `kod_pk_` plus 24 characters. NOT a secret: it is "
			+ "meant for the browser widget, which sends it in the `X-Public-Key` header next to the one-time session token. "
			+ "Null for keys created before public keys existed until one is generated with "
			+ "`POST .../api-keys/{publicId}/public-key`.";

	public static ApiKeyResponse from(UUID tenantPublicId, ApiKey key) {
		return new ApiKeyResponse(key.getPublicId(), tenantPublicId, key.getName(), key.getKeyPrefix(),
				key.getPublicKey(), sorted(key), List.copyOf(key.getAllowedIps()), key.isActive(), key.getExpiresAt(), key.getLastUsedAt(), key.getCreatedAt(),
				key.getUpdatedAt(), key.getVersion());
	}

	static List<ApiKeyScope> sorted(ApiKey key) {
		return key.getScopes().stream().sorted(Comparator.comparing(ApiKeyScope::value)).toList();
	}
}
