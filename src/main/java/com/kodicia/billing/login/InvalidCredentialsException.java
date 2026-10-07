package com.kodicia.billing.login;

/** Every login failure, whatever its cause. The message is fixed on purpose: it is returned to the client as is. */
public class InvalidCredentialsException extends RuntimeException {

	public static final String DETAIL = "Invalid credentials.";

	public InvalidCredentialsException() {
		super(DETAIL, null, false, false);
	}
}
