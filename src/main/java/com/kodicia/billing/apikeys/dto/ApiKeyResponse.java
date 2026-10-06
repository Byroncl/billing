package com.kodicia.billing.apikeys.dto;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** API view of a key. Never exposes the hash, the secret or the internal numeric ids. */
public record ApiKeyResponse(UUID publicId, UUID tenantPublicId, String name, String keyPrefix,
		List<ApiKeyScope> scopes, List<String> allowedIps, boolean active, Instant expiresAt, Instant lastUsedAt,
		Instant createdAt, Instant updatedAt, Long version) {

	public static ApiKeyResponse from(UUID tenantPublicId, ApiKey key) {
		return new ApiKeyResponse(key.getPublicId(), tenantPublicId, key.getName(), key.getKeyPrefix(),
				sorted(key), List.copyOf(key.getAllowedIps()), key.isActive(), key.getExpiresAt(), key.getLastUsedAt(), key.getCreatedAt(),
				key.getUpdatedAt(), key.getVersion());
	}

	static List<ApiKeyScope> sorted(ApiKey key) {
		return key.getScopes().stream().sorted(Comparator.comparing(ApiKeyScope::value)).toList();
	}
}
