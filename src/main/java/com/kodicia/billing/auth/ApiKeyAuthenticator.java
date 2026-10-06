package com.kodicia.billing.auth;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.repository.ApiKeyRepository;
import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Validates a raw API key (by SHA-256 hash lookup) and records its use. Never logs the key. */
@Service
public class ApiKeyAuthenticator {

	private final ApiKeyRepository keys;
	private final TenantRepository tenants;
	private final Clock clock = Clock.systemUTC();

	public ApiKeyAuthenticator(ApiKeyRepository keys, TenantRepository tenants) {
		this.keys = keys;
		this.tenants = tenants;
	}

	/** Empty when the key is unknown, inactive or expired, or its tenant is inactive or blocked. */
	@Transactional
	public Optional<MerchantPrincipal> authenticate(String rawKey) {
		Optional<ApiKey> found = keys.findByKeyHash(ApiKeySecrets.hash(rawKey));
		if (found.isEmpty()) {
			return Optional.empty();
		}
		ApiKey key = found.get();
		Instant now = clock.instant();
		if (!key.isActive() || (key.getExpiresAt() != null && !key.getExpiresAt().isAfter(now))) {
			return Optional.empty();
		}
		Optional<Tenant> tenant = tenants.findById(key.getTenantId()).filter(t -> t.isActive() && !t.isBlocked());
		if (tenant.isEmpty()) {
			return Optional.empty();
		}
		return Optional.of(new MerchantPrincipal(key.getTenantId(), tenant.get().getPublicId(), key.getId(),
				key.getScopes(), key.getAllowedIps()));
	}

	/** Records a successful use; called by the filter only once every check (incl. the IP allowlist) has passed. */
	@Transactional
	public void recordUse(Long apiKeyId) {
		keys.touchLastUsed(apiKeyId, clock.instant());
	}
}
