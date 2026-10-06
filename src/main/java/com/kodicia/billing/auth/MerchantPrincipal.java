package com.kodicia.billing.auth;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import java.util.Set;
import java.util.UUID;

/**
 * Authenticated merchant identity derived from a valid API key. Never carries the secret or its hash.
 * {@code allowedIps} are the key normalized CIDR entries; empty means no IP restriction.
 */
public record MerchantPrincipal(Long tenantId, UUID tenantPublicId, Long apiKeyId, Set<ApiKeyScope> scopes,
		Set<String> allowedIps) {

	public MerchantPrincipal {
		scopes = Set.copyOf(scopes);
		allowedIps = Set.copyOf(allowedIps);
	}

	public boolean hasScope(ApiKeyScope scope) {
		return scopes.contains(scope);
	}

	/** @throws MissingScopeException (mapped to 403) when the key does not carry the scope */
	public MerchantPrincipal requireScope(ApiKeyScope scope) {
		if (!hasScope(scope)) {
			throw new MissingScopeException(scope);
		}
		return this;
	}
}
