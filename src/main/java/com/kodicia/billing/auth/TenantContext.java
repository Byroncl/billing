package com.kodicia.billing.auth;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/** Request-scoped access to the principal set by {@link TenantAuthenticationFilter}. */
public final class TenantContext {

	public static final String ATTRIBUTE = TenantContext.class.getName() + ".PRINCIPAL";

	private TenantContext() {
	}

	/** @throws IllegalStateException outside an authenticated tenant portal request (programming error) */
	public static TenantPrincipal require() {
		RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
		Object value = attributes == null ? null : attributes.getAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
		if (value instanceof TenantPrincipal principal) {
			return principal;
		}
		throw new IllegalStateException("No authenticated tenant user in this request");
	}
}
