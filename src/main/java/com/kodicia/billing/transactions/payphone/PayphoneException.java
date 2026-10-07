package com.kodicia.billing.transactions.payphone;

/**
 * A failed Payphone interaction. The message is always a fixed, secret-free text: Payphone response bodies, tokens
 * and store ids are never carried here.
 */
public class PayphoneException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final boolean auth;

	public PayphoneException(String message) {
		this(message, false);
	}

	public PayphoneException(String message, boolean auth) {
		super(message, null, false, false);
		this.auth = auth;
	}

	/** True for a 401/403: the tenant's credentials were rejected (a configuration problem). */
	public boolean isAuth() {
		return auth;
	}
}
