package com.kodicia.billing.auth;

import com.kodicia.billing.login.LoginKind;
import com.kodicia.billing.shared.DatabaseFailures;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Protects the tenant portal: every request under {@link #PREFIX} (any HTTP method, including HEAD and OPTIONS) needs
 * {@code Authorization: Bearer <jwt>} carrying a valid {@code kind=tenant} token whose user AND tenant still exist, are
 * active and are not blocked, and whose tenant is the one the token claims. Everything is re-checked on EVERY request (one
 * statement, no cache), so deactivating or blocking a user or its tenant takes effect immediately although the token is still
 * valid. The principal (public and internal ids of the live user and tenant) is then exposed through {@link TenantContext}.
 *
 * <p>Same philosophy as {@link PlatformAuthenticationFilter}: every failure of the token itself (missing, malformed, forged,
 * expired, wrong algorithm/issuer/kind, unknown, inactive or blocked user or tenant, a tenant that is not the user's) is the
 * same {@code 401} with the same fixed text, so a caller cannot learn why; a valid <em>platform</em> token gets {@code 403}
 * (the mirror of a tenant token on the admin prefixes); a database outage is the standard {@code 503}, never a 401 and never a
 * pass; with no verifier or no user lookup registered every protected request is rejected.
 *
 * <p>Path matching reuses {@link RequestPaths}: the path is decoded once and {@code ;params}, {@code //}, dot segments and case
 * are normalized away, a malformed escape counts as protected. The match is by SEGMENT ({@link RequestPaths#isUnder}), not by
 * text prefix, on purpose: {@code /api/v1/tenant} must not swallow the admin prefix {@code /api/v1/tenants} (whose own filter
 * protects every spelling that merely begins with it), and the other way round. {@link #appliesTo} is the one predicate; the
 * rate limiter classifies with the same rule ({@code RequestSurfaces}) and a test keeps the two in step.
 */
public class TenantAuthenticationFilter extends OncePerRequestFilter {

	/** THE tenant portal prefix, lower case. The tenant API docs group and the rate limiter derive from it too. */
	public static final String PREFIX = "/api/v1/tenant";

	static final String SCHEME = "Bearer ";
	static final int MAX_TOKEN_LENGTH = 4096;
	/** Fixed on purpose, and the very text of the platform filter: never says why. */
	static final String UNAUTHORIZED = "Missing or invalid access token.";
	static final String FORBIDDEN = "This endpoint requires a tenant access token.";

	private final ObjectProvider<AccessTokenVerifier> verifier;
	private final ObjectProvider<TenantUserLookup> users;
	private final ObjectProvider<TenantCors> cors;

	public TenantAuthenticationFilter(ObjectProvider<AccessTokenVerifier> verifier, ObjectProvider<TenantUserLookup> users) {
		this(verifier, users, null);
	}

	/** {@code cors} (may be null) adds the per-tenant CORS headers once the user is known to be live. */
	public TenantAuthenticationFilter(ObjectProvider<AccessTokenVerifier> verifier, ObjectProvider<TenantUserLookup> users,
			ObjectProvider<TenantCors> cors) {
		this.verifier = verifier;
		this.users = users;
		this.cors = cors;
	}

	/** True when the request is under the tenant prefix (after normalization), or its path is a malformed escape. */
	public static boolean appliesTo(HttpServletRequest request) {
		return RequestPaths.isUnder(request, PREFIX);
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !appliesTo(request);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		AccessTokenVerifier tokens = verifier.getIfAvailable();
		TenantUserLookup lookup = users.getIfAvailable();
		String raw = bearerToken(request);
		if (raw == null || tokens == null || lookup == null) {
			unauthorized(request, response);
			return;
		}
		Optional<VerifiedAccessToken> verified;
		try {
			verified = verify(tokens, raw);
		}
		catch (RuntimeException e) {
			DatabaseFailures.failClosed(request, response, e, "tenant token verification");
			return;
		}
		if (verified.isEmpty()) {
			unauthorized(request, response);
			return;
		}
		VerifiedAccessToken token = verified.get();
		if (token.kind() == LoginKind.PLATFORM) {
			ProblemResponses.write(request, response, HttpStatus.FORBIDDEN, FORBIDDEN);
			return;
		}
		if (token.kind() != LoginKind.TENANT || token.tenantPublicId() == null) {
			unauthorized(request, response);
			return;
		}
		Optional<TenantPrincipal> principal;
		try {
			principal = lookup.findLive(token.subject(), token.tenantPublicId());
		}
		catch (RuntimeException e) {
			// A database outage is a 503, never the 401 of a refused token: the user may be perfectly valid.
			DatabaseFailures.failClosed(request, response, e, "tenant user lookup");
			return;
		}
		if (principal == null || principal.isEmpty()) {
			unauthorized(request, response);
			return;
		}
		request.setAttribute(TenantContext.ATTRIBUTE, principal.get());
		TenantCors tenantCors = cors == null ? null : cors.getIfAvailable();
		if (tenantCors != null) {
			tenantCors.apply(request, response, principal.get().tenantId());
		}
		chain.doFilter(request, response);
	}

	/**
	 * Any unexpected failure while verifying is a refusal, never a pass. The one exception is a database outage (should a
	 * verifier ever consult the database): that propagates so the caller answers 503, not 401.
	 */
	private static Optional<VerifiedAccessToken> verify(AccessTokenVerifier tokens, String raw) {
		try {
			Optional<VerifiedAccessToken> result = tokens.verify(raw);
			return result == null ? Optional.empty() : result;
		}
		catch (RuntimeException e) {
			if (DatabaseFailures.isConnectionFailure(e)) {
				throw e;
			}
			return Optional.empty();
		}
	}

	/** The token of exactly one {@code Authorization: Bearer} header, or null. The scheme is case-insensitive. */
	private static String bearerToken(HttpServletRequest request) {
		List<String> values = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
		if (values.size() != 1) {
			return null;
		}
		String value = values.get(0);
		if (value == null || value.length() <= SCHEME.length() || !value.regionMatches(true, 0, SCHEME, 0, SCHEME.length())) {
			return null;
		}
		String token = value.substring(SCHEME.length());
		return token.isBlank() || token.length() > MAX_TOKEN_LENGTH ? null : token;
	}

	private static void unauthorized(HttpServletRequest request, HttpServletResponse response) throws IOException {
		response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
		ProblemResponses.write(request, response, HttpStatus.UNAUTHORIZED, UNAUTHORIZED);
	}
}
