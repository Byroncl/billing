package com.kodicia.billing.auth;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/** Request-scoped access to the checkout session set by {@link CheckoutTokenFilter}. */
public final class CheckoutContext {

	static final String ATTRIBUTE = CheckoutContext.class.getName() + ".SESSION";

	private CheckoutContext() {
	}

	/** @throws IllegalStateException outside an authenticated checkout request (programming error) */
	public static CheckoutSessionAccess require() {
		RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
		Object value = attributes == null ? null
				: attributes.getAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
		if (value instanceof CheckoutSessionAccess session) {
			return session;
		}
		throw new IllegalStateException("No authenticated checkout session in this request");
	}
}
