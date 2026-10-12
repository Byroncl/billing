package com.kodicia.billing.login;

import java.time.Instant;
import java.util.UUID;

/**
 * What a valid refresh token says: whose it is, the tenant it claims, the fingerprint of the password it was cut for and when
 * the whole session started (the first login; a rotation keeps it).
 */
public record VerifiedRefreshToken(UUID subject, UUID tenantPublicId, String passwordFingerprint, Instant sessionStart) {

	/** Never prints the fingerprint. */
	@Override
	public String toString() {
		return "VerifiedRefreshToken[subject=" + subject + ", tenant=" + tenantPublicId + "]";
	}
}
