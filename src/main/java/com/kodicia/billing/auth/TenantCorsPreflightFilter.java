package com.kodicia.billing.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Answers CORS preflights for the tenant portal ({@code /api/v1/tenant/**}) and its two public endpoints
 * ({@code /api/v1/auth/tenant/login} and {@code .../refresh}) BEFORE the tenant authentication (a preflight carries no token).
 * Like the checkout preflight it cannot be tied to a tenant, so it is answered for any syntactically sane origin and carries no
 * data; which origin may actually READ an answer is decided per tenant on the real request ({@link TenantCors}).
 */
public class TenantCorsPreflightFilter extends OncePerRequestFilter {

	/** The tenant public endpoints of the auth area. */
	public static final String AUTH_PREFIX = "/api/v1/auth/tenant";
	static final String ALLOW_METHODS = "GET, POST, PUT, PATCH, DELETE, OPTIONS";
	static final String ALLOW_HEADERS = "Authorization, Content-Type, Idempotency-Key";
	static final String MAX_AGE_SECONDS = "600";

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !(RequestPaths.isUnder(request, TenantAuthenticationFilter.PREFIX) || RequestPaths.isUnder(request, AUTH_PREFIX))
				|| !HttpMethod.OPTIONS.matches(request.getMethod()) || request.getHeader(HttpHeaders.ORIGIN) == null
				|| request.getHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD) == null;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String origin = request.getHeader(HttpHeaders.ORIGIN);
		response.setStatus(HttpServletResponse.SC_NO_CONTENT);
		response.addHeader(HttpHeaders.VARY, HttpHeaders.ORIGIN);
		if (TenantCors.SANE_ORIGIN.matcher(origin).matches()) {
			response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin);
			response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, ALLOW_METHODS);
			response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, ALLOW_HEADERS);
			response.setHeader(HttpHeaders.ACCESS_CONTROL_MAX_AGE, MAX_AGE_SECONDS);
		}
	}
}
