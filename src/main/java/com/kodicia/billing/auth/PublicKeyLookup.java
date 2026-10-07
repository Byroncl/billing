package com.kodicia.billing.auth;

import java.util.Optional;

/**
 * Port implemented by the apikeys module: finds an API key by its public key, by EXACT match on the stored value.
 * When no implementation is registered every widget request is rejected (fail closed).
 */
@FunctionalInterface
public interface PublicKeyLookup {

	Optional<PublicKeyAccess> findByPublicKey(String publicKey);
}
