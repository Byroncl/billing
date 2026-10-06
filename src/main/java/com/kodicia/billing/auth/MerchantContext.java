package com.kodicia.billing.auth;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/** Request-scoped access to the principal set by {@link ApiKeyAuthenticationFilter}. */
public final class MerchantContext {

	static final String ATTRIBUTE = MerchantContext.class.getName() + ".PRINCIPAL";

	private MerchantContext() {
	}

	/** @throws IllegalStateException outside an authenticated merchant request (programming error) */
	public static MerchantPrincipal require() {
		RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
		Object value = attributes == null ? null
				: attributes.getAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
		if (value instanceof MerchantPrincipal principal) {
			return principal;
		}
		throw new IllegalStateException("No authenticated merchant in this request");
	}

	/** Current principal, verifying it carries the scope (else {@link MissingScopeException}, 403). */
	public static MerchantPrincipal requireScope(ApiKeyScope scope) {
		return require().requireScope(scope);
	}
}
