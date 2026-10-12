package com.kodicia.billing.login;

/** Every refresh failure, whatever its cause. The message is fixed on purpose: it is returned to the client as is. */
public class InvalidRefreshTokenException extends RuntimeException {

	public static final String DETAIL = "Invalid refresh token.";

	public InvalidRefreshTokenException() {
		super(DETAIL, null, false, false);
	}
}
