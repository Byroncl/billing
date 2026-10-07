package com.kodicia.billing.login;

import java.util.Optional;

/** Who is logging in: Kodicia staff ({@code platform_users}) or a tenant's user ({@code users}). */
public enum LoginKind {

	PLATFORM("platform"), TENANT("tenant");

	private final String claimValue;

	LoginKind(String claimValue) {
		this.claimValue = claimValue;
	}

	/** Value of the {@code kind} claim and of the {@code kind} field of the login response. */
	public String claimValue() {
		return claimValue;
	}

	/** Exact, case-sensitive match: anything else is not a kind. */
	public static Optional<LoginKind> fromClaim(String value) {
		for (LoginKind kind : values()) {
			if (kind.claimValue.equals(value)) {
				return Optional.of(kind);
			}
		}
		return Optional.empty();
	}
}
