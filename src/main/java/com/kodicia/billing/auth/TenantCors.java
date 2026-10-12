package com.kodicia.billing.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

/**
 * Per-tenant CORS of the tenant portal: the REAL answers (not the preflight, see {@link TenantCorsPreflightFilter}) carry
 * {@code Access-Control-Allow-Origin} only when the request's {@code Origin} is in the {@code allowedOrigins} of the tenant of
 * the authenticated user (the same list and the same {@link CheckoutOriginPolicy} the checkout widget uses). An origin that is
 * not allowed is not refused (the bearer token, not the origin, is the credential): it just never gets the header, so a browser
 * will not let that page read the answer. No credentials mode is ever enabled ({@code Access-Control-Allow-Credentials} is
 * never sent). {@code Vary: Origin} is always added so a cache never serves one origin's answer to another.
 */
@Component
public class TenantCors {

	/** What a browser page may read besides the safe headers. */
	static final String EXPOSE_HEADERS = "Idempotent-Replayed, Retry-After, Location";
	/** Only characters that can appear in a serialized origin; keeps header injection and junk out of the echo. */
	static final Pattern SANE_ORIGIN = Pattern.compile("https?://[A-Za-z0-9.-]{1,253}(:[0-9]{1,5})?");

	private final ObjectProvider<CheckoutOriginPolicy> policy;

	public TenantCors(ObjectProvider<CheckoutOriginPolicy> policy) {
		this.policy = policy;
	}

	/** Adds the CORS headers for {@code tenantId} when the request's origin is one of its allowed origins. Never throws. */
	public void apply(HttpServletRequest request, HttpServletResponse response, Long tenantId) {
		response.addHeader(HttpHeaders.VARY, HttpHeaders.ORIGIN);
		String origin = request.getHeader(HttpHeaders.ORIGIN);
		CheckoutOriginPolicy origins = policy.getIfAvailable();
		if (origin == null || origins == null || tenantId == null || !SANE_ORIGIN.matcher(origin).matches()) {
			return;
		}
		boolean allowed;
		try {
			allowed = origins.isAllowed(tenantId, origin);
		}
		catch (RuntimeException e) {
			allowed = false; // fail closed: the request itself meets the database failure on its own path
		}
		if (allowed) {
			response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin);
			response.setHeader(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, EXPOSE_HEADERS);
		}
	}
}
