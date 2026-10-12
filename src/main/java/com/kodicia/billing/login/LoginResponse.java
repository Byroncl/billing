package com.kodicia.billing.login;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.UUID;

/**
 * Successful login. {@code subject} is the user's public id; {@code expiresIn} is in seconds. A TENANT login (and a refresh)
 * also carries {@code refreshToken} and {@code refreshExpiresIn}; they are absent for a platform login, whose shape is unchanged.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LoginResponse(String accessToken, String tokenType, long expiresIn, String kind, UUID subject,
		String refreshToken, Long refreshExpiresIn) {

	public LoginResponse(String accessToken, String tokenType, long expiresIn, String kind, UUID subject) {
		this(accessToken, tokenType, expiresIn, kind, subject, null, null);
	}

	static LoginResponse from(IssuedAccessToken issued) {
		return new LoginResponse(issued.token(), "Bearer", issued.expiresInSeconds(), issued.kind().claimValue(),
				issued.subject());
	}

	static LoginResponse from(IssuedAccessToken issued, IssuedRefreshToken refresh) {
		return new LoginResponse(issued.token(), "Bearer", issued.expiresInSeconds(), issued.kind().claimValue(),
				issued.subject(), refresh.token(), refresh.expiresInSeconds());
	}

	/** Never prints the tokens. */
	@Override
	public String toString() {
		return "LoginResponse[kind=" + kind + ", subject=" + subject + ", expiresIn=" + expiresIn + "]";
	}
}
