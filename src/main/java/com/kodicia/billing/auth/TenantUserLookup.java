package com.kodicia.billing.auth;

import java.util.Optional;
import java.util.UUID;

/**
 * Port implemented by the users module: finds a tenant user that is LIVE right now. Queried on EVERY tenant portal request
 * (no cache), so deactivating or blocking the user or its tenant takes effect immediately although the token is still valid.
 * When no implementation is registered every request is rejected (fail closed).
 */
public interface TenantUserLookup {

	/**
	 * The principal of the user with {@code userPublicId} when ALL of these hold: the user exists, is active and is not
	 * blocked; its tenant exists, is active and is not blocked; and that tenant is the one with {@code tenantPublicId} (the
	 * tenant the token claims). Anything else, including a pairing that does not match, is empty. A database failure
	 * propagates (the filter turns a connection failure into the standard 503).
	 */
	Optional<TenantPrincipal> findLive(UUID userPublicId, UUID tenantPublicId);
}
