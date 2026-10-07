package com.kodicia.billing.apikeys.service;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.repository.ApiKeyRepository;
import com.kodicia.billing.auth.PublicKeyAccess;
import com.kodicia.billing.auth.PublicKeyLookup;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Implements the auth module's port so the checkout filter can resolve the {@code X-Public-Key} header to an API
 * key. The lookup is by EXACT match on the stored value (and re-checked in Java, so a database collation that folds
 * case or ignores trailing spaces can never make a near-miss succeed). Only non-secret facts are returned.
 */
@Component
public class PublicKeyLookupAdapter implements PublicKeyLookup {

	private final ApiKeyRepository keys;
	private final TenantRepository tenants;

	public PublicKeyLookupAdapter(ApiKeyRepository keys, TenantRepository tenants) {
		this.keys = keys;
		this.tenants = tenants;
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<PublicKeyAccess> findByPublicKey(String publicKey) {
		if (publicKey == null || publicKey.isEmpty()) {
			return Optional.empty();
		}
		return keys.findByPublicKey(publicKey).filter(key -> publicKey.equals(key.getPublicKey())).map(this::access);
	}

	private PublicKeyAccess access(ApiKey key) {
		boolean tenantUsable = tenants.findById(key.getTenantId()).filter(t -> t.isActive() && !t.isBlocked())
				.map(Tenant::getId).isPresent();
		return new PublicKeyAccess(key.getId(), key.getTenantId(), key.isActive(), key.getExpiresAt(), tenantUsable);
	}
}
