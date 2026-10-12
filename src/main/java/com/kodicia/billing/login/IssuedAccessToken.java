package com.kodicia.billing.login;

import java.util.UUID;

/** A freshly signed access token and what the login response reports about it ({@code tenantPublicId}: tenant tokens only). */
public record IssuedAccessToken(String token, long expiresInSeconds, LoginKind kind, UUID subject,
		UUID tenantPublicId) {

	/** Never prints the token. */
	@Override
	public String toString() {
		return "IssuedAccessToken[kind=" + kind + ", subject=" + subject + ", expiresInSeconds=" + expiresInSeconds + "]";
	}
}
