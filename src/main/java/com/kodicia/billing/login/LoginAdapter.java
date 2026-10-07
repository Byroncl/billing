package com.kodicia.billing.login;

import java.util.Optional;

/**
 * Port of a login source (one adapter per user table). {@link #authenticate} returns empty for ANY failure
 * (unknown email, wrong password, inactive, blocked, blocked tenant, ...) so the caller cannot tell which, and every
 * call costs one BCrypt verification whether or not the email exists.
 */
public interface LoginAdapter {

	LoginKind kind();

	Optional<AuthenticatedPrincipal> authenticate(String email, String password);
}
