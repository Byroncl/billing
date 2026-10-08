package com.kodicia.billing.login;

import java.util.Optional;

/**
 * Port of a login source (one adapter per user table). {@link #authenticate} returns empty for ANY failure
 * (unknown email, wrong password, inactive, blocked, blocked tenant, ...) so the caller cannot tell which, and every
 * call costs one BCrypt verification whether or not the email exists.
 */
public interface LoginAdapter {

	LoginKind kind();

	/**
	 * @param recordLogin whether a success updates the user's last login time; false while the (account, address) pair is
	 *                    locked, where the answer is a failure whatever the password (the verification still runs)
	 */
	Optional<AuthenticatedPrincipal> authenticate(String email, String password, boolean recordLogin);

	default Optional<AuthenticatedPrincipal> authenticate(String email, String password) {
		return authenticate(email, password, true);
	}
}
