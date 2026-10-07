package com.kodicia.billing.login;

import java.util.UUID;

/** Successful login. {@code subject} is the user's public id; {@code expiresIn} is in seconds. */
public record LoginResponse(String accessToken, String tokenType, long expiresIn, String kind, UUID subject) {

	static LoginResponse from(IssuedAccessToken issued) {
		return new LoginResponse(issued.token(), "Bearer", issued.expiresInSeconds(), issued.kind().claimValue(),
				issued.subject());
	}

	/** Never prints the token. */
	@Override
	public String toString() {
		return "LoginResponse[kind=" + kind + ", subject=" + subject + ", expiresIn=" + expiresIn + "]";
	}
}
