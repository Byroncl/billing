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
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates {@code /api/v1/checkout/**} with the one-time {@code X-Checkout-Token} AND the {@code X-Public-Key}
 * header of the API key that created the session (both are always required) and, when the request carries an
 * {@code Origin}, enforces the session tenant's allowed origins (CORS headers are added only for allowed origins).
 */
public class CheckoutTokenFilter extends OncePerRequestFilter {

	public static final String HEADER = "X-Checkout-Token";
	/** Public (publishable) key header; required together with the token on every widget request. */
	public static final String PUBLIC_KEY_HEADER = "X-Public-Key";
	static final String PREFIX = "/api/v1/checkout";
	static final int MAX_TOKEN_LENGTH = 256;
	static final int MAX_PUBLIC_KEY_LENGTH = 256;
	static final String UNAUTHORIZED = "Missing or invalid checkout token or public key.";
	static final String GONE = "The checkout session has expired or is no longer open.";
	static final String ORIGIN_FORBIDDEN = "Origin not allowed.";
	/** The one endpoint (with GET) that may still be read after the session completed, inside the result window. */
	static final String RESULT_PATH = PREFIX + "/session/result";

	private final ObjectProvider<CheckoutSessionLookup> lookup;
	private final ObjectProvider<PublicKeyLookup> publicKeys;
	private final ObjectProvider<CheckoutOriginPolicy> originPolicy;
	private final Duration resultWindow;
	private final Clock clock;

	public CheckoutTokenFilter(ObjectProvider<CheckoutSessionLookup> lookup, ObjectProvider<PublicKeyLookup> publicKeys,
			ObjectProvider<CheckoutOriginPolicy> originPolicy, Duration resultWindow) {
		this(lookup, publicKeys, originPolicy, resultWindow, Clock.systemUTC());
	}

	CheckoutTokenFilter(ObjectProvider<CheckoutSessionLookup> lookup, ObjectProvider<PublicKeyLookup> publicKeys,
			ObjectProvider<CheckoutOriginPolicy> originPolicy, Duration resultWindow, Clock clock) {
		this.lookup = lookup;
		this.publicKeys = publicKeys;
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
		String publicKey = singlePublicKey(request);
		CheckoutSessionLookup sessions = lookup.getIfAvailable();
		PublicKeyLookup keys = publicKeys.getIfAvailable();
		// Every way of failing authentication (including a missing, repeated or oversized public key header) is the
		// same 401, byte for byte, and happens before any database access.
		if (raw == null || raw.isBlank() || raw.length() > MAX_TOKEN_LENGTH || publicKey == null || sessions == null
				|| keys == null) {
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
		// The public key must belong to the key that created the session. Checked right after the token and before the
		// origin and the session state, so a wrong key learns nothing else; any failure is the generic 401.
		boolean keyOk;
		try {
			keyOk = publicKeyMatches(keys, publicKey, session);
		}
		catch (RuntimeException e) {
			DatabaseFailures.failClosed(request, response, e, "checkout public key lookup");
			return;
		}
		if (!keyOk) {
			ProblemResponses.write(request, response, HttpStatus.UNAUTHORIZED, UNAUTHORIZED);
			return;
		}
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

	/** The one public key header value, or null when it is missing, repeated, blank or longer than the cap. */
	private static String singlePublicKey(HttpServletRequest request) {
		var values = Collections.list(request.getHeaders(PUBLIC_KEY_HEADER));
		if (values.size() != 1) {
			return null;
		}
		String value = values.get(0);
		return value == null || value.isBlank() || value.length() > MAX_PUBLIC_KEY_LENGTH ? null : value;
	}

	/**
	 * True only when the public key exists (exact match), is active and unexpired, its tenant is active and not blocked,
	 * it belongs to the session's tenant, and it is the key that created the session. Sessions without a creating key
	 * (created before V15) never match.
	 */
	private boolean publicKeyMatches(PublicKeyLookup keys, String publicKey, CheckoutSessionAccess session) {
		if (session.apiKeyId() == null) {
			return false;
		}
		Optional<PublicKeyAccess> key = keys.findByPublicKey(publicKey);
		return key.isPresent() && key.get().isUsableAt(clock.instant())
				&& Objects.equals(key.get().apiKeyId(), session.apiKeyId())
				&& Objects.equals(key.get().tenantId(), session.tenantId());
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
