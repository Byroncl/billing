package com.kodicia.billing.auth;

import java.time.Instant;

/**
 * Minimal view of an API key's public (publishable) key needed to authenticate a widget request. It carries no
 * secret and no hash. {@code tenantUsable} is false when the key's tenant is inactive or blocked.
 */
public record PublicKeyAccess(Long apiKeyId, Long tenantId, boolean active, Instant expiresAt, boolean tenantUsable) {

	/** True when the key is active, not expired at {@code now} (expiry instant exclusive) and its tenant is usable. */
	public boolean isUsableAt(Instant now) {
		return active && tenantUsable && (expiresAt == null || expiresAt.isAfter(now));
	}
}
