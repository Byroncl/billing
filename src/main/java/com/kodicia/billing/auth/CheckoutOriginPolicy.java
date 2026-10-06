package com.kodicia.billing.auth;

/**
 * Port implemented by the configurations module: decides whether a browser Origin may call the widget API on behalf
 * of a tenant. When no implementation is registered every request carrying an Origin is rejected (fail closed).
 */
public interface CheckoutOriginPolicy {

	/** True when {@code origin} (the raw Origin header) is in the tenant's allowlist; false for no allowlist. */
	boolean isAllowed(Long tenantId, String origin);
}
