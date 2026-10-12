package com.kodicia.billing.login;

/** A freshly signed tenant refresh token and its remaining lifetime in seconds. */
public record IssuedRefreshToken(String token, long expiresInSeconds) {

	/** Never prints the token. */
	@Override
	public String toString() {
		return "IssuedRefreshToken[expiresInSeconds=" + expiresInSeconds + "]";
	}
}
