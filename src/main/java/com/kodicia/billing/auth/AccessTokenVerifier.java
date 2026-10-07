package com.kodicia.billing.auth;

import java.util.Optional;

/**
 * Port implemented by the login module: validates a compact access token (signature, pinned algorithm, issuer,
 * expiry, kind) and returns its identity. Empty for ANY problem, so a caller cannot tell why a token was refused.
 * When no implementation is registered the protection filter rejects every request (fail closed).
 */
public interface AccessTokenVerifier {

	Optional<VerifiedAccessToken> verify(String token);
}
