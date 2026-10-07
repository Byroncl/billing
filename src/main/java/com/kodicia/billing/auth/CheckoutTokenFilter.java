package com.kodicia.billing.auth;

import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.shared.DatabaseFailures;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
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
	/** The one endpoint (with GET) that may still be read after the session completed, inside the result window. */
	static final String RESULT_PATH = PREFIX + "/session/result";

	private final ObjectProvider<CheckoutSessionLookup> lookup;
	private final ObjectProvider<CheckoutOriginPolicy> originPolicy;
	private final Duration resultWindow;
	private final Clock clock;

	public CheckoutTokenFilter(ObjectProvider<CheckoutSessionLookup> lookup,
			ObjectProvider<CheckoutOriginPolicy> originPolicy, Duration resultWindow) {
		this(lookup, originPolicy, resultWindow, Clock.systemUTC());
	}

	CheckoutTokenFilter(ObjectProvider<CheckoutSessionLookup> lookup, ObjectProvider<CheckoutOriginPolicy> originPolicy,
			Duration resultWindow, Clock clock) {
		this.lookup = lookup;
		this.originPolicy = originPolicy;
		this.resultWindow = resultWindow;
		this.clock = clock;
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
		Optional<CheckoutSessionAccess> found;
		try {
			found = sessions.findByTokenHash(ApiKeySecrets.hash(raw.strip()));
		}
		catch (RuntimeException e) {
			DatabaseFailures.failClosed(request, response, e, "checkout token lookup");
			return;
		}
		if (found.isEmpty()) {
			ProblemResponses.write(request, response, HttpStatus.UNAUTHORIZED, UNAUTHORIZED);
			return;
		}
		CheckoutSessionAccess session = found.get();
		// Checked before the session state so a foreign origin learns nothing about the session.
		boolean originOk;
		try {
			originOk = originAllowed(request, response, session);
		}
		catch (RuntimeException e) {
			// Nothing of the CORS answer survives: the 503 carries no Access-Control-Allow-Origin.
			if (DatabaseFailures.isConnectionFailure(e)) {
				response.reset();
			}
			DatabaseFailures.failClosed(request, response, e, "checkout origin policy");
			return;
		}
		if (!originOk) {
			ProblemResponses.write(request, response, HttpStatus.FORBIDDEN, ORIGIN_FORBIDDEN);
			return;
		}
		if (!stateAllows(request, session)) {
			ProblemResponses.write(request, response, HttpStatus.GONE, GONE);
			return;
		}
		request.setAttribute(CheckoutContext.ATTRIBUTE, session);
		chain.doFilter(request, response);
	}

	/**
	 * An OPEN, unexpired session may use any widget endpoint. A COMPLETED session may only read its result, i.e. exactly
	 * {@code GET /api/v1/checkout/session/result}, and only within the result window after it completed. Expired,
	 * CANCELLED and every other combination are rejected.
	 */
	private boolean stateAllows(HttpServletRequest request, CheckoutSessionAccess session) {
		Instant now = clock.instant();
		if (session.state() == CheckoutSessionAccess.State.OPEN) {
			return !session.isExpired(now);
		}
		return session.state() == CheckoutSessionAccess.State.COMPLETED && isResultRead(request)
				&& session.isCompletedWithin(resultWindow, now);
	}

	private static boolean isResultRead(HttpServletRequest request) {
		return HttpMethod.GET.name().equals(request.getMethod()) && RequestPaths.isExactly(request, RESULT_PATH);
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
