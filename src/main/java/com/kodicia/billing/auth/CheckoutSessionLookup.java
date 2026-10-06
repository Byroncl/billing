package com.kodicia.billing.auth;

import java.util.Optional;

/**
 * Port implemented by the transactions module: finds a checkout session by the SHA-256 hash of its
 * token. When no implementation is registered every checkout request is rejected (fail closed).
 */
public interface CheckoutSessionLookup {

	Optional<CheckoutSessionAccess> findByTokenHash(String tokenHash);
}
