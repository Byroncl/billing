package com.kodicia.billing.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Answers CORS preflights for {@code /api/v1/checkout/**} before the token filter (allowing the {@code X-Checkout-Token}
 * and {@code X-Public-Key} request headers). A preflight carries neither header, so
 * it cannot be tied to a tenant: it is answered for any (syntactically sane) origin and carries no data. The real
 * request is what {@link CheckoutTokenFilter} checks against the tenant's allowed origins.
 */
public class CheckoutCorsPreflightFilter extends OncePerRequestFilter {

	static final String ALLOW_METHODS = "GET, POST, OPTIONS";
	static final String ALLOW_HEADERS = CheckoutTokenFilter.HEADER + ", " + CheckoutTokenFilter.PUBLIC_KEY_HEADER + ", Content-Type";
	static final String MAX_AGE_SECONDS = "600";

	/** Only characters that can appear in a serialized origin; keeps header injection and junk out of the echo. */
	private static final Pattern SANE_ORIGIN = Pattern.compile("https?://[A-Za-z0-9.-]{1,253}(:[0-9]{1,5})?");

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !RequestPaths.isUnder(request, CheckoutTokenFilter.PREFIX)
				|| !HttpMethod.OPTIONS.matches(request.getMethod())
				|| request.getHeader(HttpHeaders.ORIGIN) == null
				|| request.getHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD) == null;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String origin = request.getHeader(HttpHeaders.ORIGIN);
		response.setStatus(HttpServletResponse.SC_NO_CONTENT);
		response.addHeader(HttpHeaders.VARY, HttpHeaders.ORIGIN);
		if (origin != null && SANE_ORIGIN.matcher(origin).matches()) {
			response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin);
			response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, ALLOW_METHODS);
			response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, ALLOW_HEADERS);
			response.setHeader(HttpHeaders.ACCESS_CONTROL_MAX_AGE, MAX_AGE_SECONDS);
		}
	}
}
