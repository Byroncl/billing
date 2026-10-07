package com.kodicia.billing.auth;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/** Request-scoped access to the principal set by {@link PlatformAuthenticationFilter}. */
public final class PlatformContext {

	public static final String ATTRIBUTE = PlatformContext.class.getName() + ".PRINCIPAL";

	private PlatformContext() {
	}

	/** @throws IllegalStateException outside an authenticated platform request (programming error) */
	public static PlatformPrincipal require() {
		RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
		Object value = attributes == null ? null
				: attributes.getAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
		if (value instanceof PlatformPrincipal principal) {
			return principal;
		}
		throw new IllegalStateException("No authenticated platform user in this request");
	}
}
