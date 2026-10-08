package com.kodicia.billing.transactions.payphone;

/**
 * A failed Payphone interaction. The message is always a fixed, secret-free text: Payphone response bodies, tokens
 * and store ids are never carried here.
 */
public class PayphoneException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final boolean auth;
	private final boolean rateLimited;

	public PayphoneException(String message) {
		this(message, false, false);
	}

	public PayphoneException(String message, boolean auth) {
		this(message, auth, false);
	}

	public PayphoneException(String message, boolean auth, boolean rateLimited) {
		super(message, null, false, false);
		this.auth = auth;
		this.rateLimited = rateLimited;
	}

	/** True for a 401/403: the tenant's credentials were rejected (a configuration problem). */
	public boolean isAuth() {
		return auth;
	}

	/**
	 * True for an HTTP 429: Payphone says we are sending too many requests. The shared code learns it through
	 * {@link PayphoneGatewayAdapter#isRateLimited} and treats it as transient.
	 */
	public boolean isRateLimited() {
		return rateLimited;
	}
}
