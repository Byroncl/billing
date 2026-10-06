package com.kodicia.billing.auth;

import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.Collections;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/** Authenticates {@code /api/v1/checkout/**} with the {@code X-Checkout-Token} header and, when the request carries an
 * {@code Origin}, enforces the session tenant's allowed origins (CORS headers are added only for allowed origins).
 */
public class CheckoutTokenFilter extends OncePerRequestFilter {

	public static final String HEADER = "X-Checkout-Token";
	static final String PREFIX = "/api/v1/checkout";
	static final int MAX_TOKEN_LENGTH = 256;
	static final String UNAUTHORIZED = "Missing or invalid checkout token.";
	static final String GONE = "The checkout session has expired or is no longer open.";
	static final String ORIGIN_FORBIDDEN = "Origin not allowed.";

	private final ObjectProvider<CheckoutSessionLookup> lookup;
	private final ObjectProvider<CheckoutOriginPolicy> originPolicy;
	private final Clock clock = Clock.systemUTC();

	public CheckoutTokenFilter(ObjectProvider<CheckoutSessionLookup> lookup,
			ObjectProvider<CheckoutOriginPolicy> originPolicy) {
		this.lookup = lookup;
		this.originPolicy = originPolicy;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !RequestPaths.isUnder(request, PREFIX);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String raw = request.getHeader(HEADER);
		CheckoutSessionLookup sessions = lookup.getIfAvailable();
		if (raw == null || raw.isBlank() || raw.length() > MAX_TOKEN_LENGTH || sessions == null) {
			ProblemResponses.write(request, response, HttpStatus.UNAUTHORIZED, UNAUTHORIZED);
			return;
		}
		Optional<CheckoutSessionAccess> found = sessions.findByTokenHash(ApiKeySecrets.hash(raw.strip()));
		if (found.isEmpty()) {
			ProblemResponses.write(request, response, HttpStatus.UNAUTHORIZED, UNAUTHORIZED);
			return;
		}
		CheckoutSessionAccess session = found.get();
		// Checked before the session state so a foreign origin learns nothing about the session.
		if (!originAllowed(request, response, session)) {
			ProblemResponses.write(request, response, HttpStatus.FORBIDDEN, ORIGIN_FORBIDDEN);
			return;
		}
		if (session.state() != CheckoutSessionAccess.State.OPEN || session.isExpired(clock.instant())) {
			ProblemResponses.write(request, response, HttpStatus.GONE, GONE);
			return;
		}
		request.setAttribute(CheckoutContext.ATTRIBUTE, session);
		chain.doFilter(request, response);
	}

	/**
	 * Requests without an Origin (non-browser clients) pass: the token is the authentication. With an Origin it must
	 * be exactly one header value and be in the tenant's allowlist; then the CORS response headers are added.
	 */
	private boolean originAllowed(HttpServletRequest request, HttpServletResponse response,
			CheckoutSessionAccess session) {
		response.addHeader(HttpHeaders.VARY, HttpHeaders.ORIGIN);
		var values = Collections.list(request.getHeaders(HttpHeaders.ORIGIN));
		if (values.isEmpty()) {
			return true;
		}
		CheckoutOriginPolicy policy = originPolicy.getIfAvailable();
		if (values.size() != 1 || policy == null || !policy.isAllowed(session.tenantId(), values.get(0))) {
			return false;
		}
		// Allowed origins are stored normalized (lowercase), so echoing the lowercased value never reflects raw input.
		response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, values.get(0).toLowerCase(java.util.Locale.ROOT));
		return true;
	}
}
