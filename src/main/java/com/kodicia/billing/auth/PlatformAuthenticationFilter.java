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
 * Protects the admin API: every request under {@link #PROTECTED_PREFIXES} (any HTTP method, including HEAD and
 * OPTIONS) needs {@code Authorization: Bearer <jwt>} carrying a valid {@code kind=platform} token whose user still
 * exists, is active and is not blocked. The user is re-checked on EVERY request, so deactivating or blocking takes
 * effect immediately.
 *
 * <p>Every failure of the token itself (missing, malformed, forged, expired, wrong algorithm/issuer/kind, unknown or
 * deactivated user) is the same {@code 401} with the same fixed text, so a caller cannot learn why. A valid
 * <em>tenant</em> token gets {@code 403}. The filter fails closed: with no verifier or no user lookup registered
 * every protected request is rejected. Path matching reuses {@link RequestPaths} (decoded once, {@code ;params},
 * {@code //}, dot segments and case are normalized away, malformed escapes count as protected).
 */
public class PlatformAuthenticationFilter extends OncePerRequestFilter {

	/**
	 * THE list of protected admin prefixes, all lowercase. Adding an admin area
	 * means adding one entry here; the admin API docs group derives its paths from it too.
	 */
	public static final List<String> PROTECTED_PREFIXES = List.of("/api/v1/tenants", "/api/v1/gateways",
			"/api/v1/platform-users", "/api/v1/admin");

	static final String SCHEME = "Bearer ";
	static final int MAX_TOKEN_LENGTH = 4096;
	/** Fixed on purpose: never says whether the token was missing, forged, expired or its user disabled. */
	static final String UNAUTHORIZED = "Missing or invalid access token.";
	static final String FORBIDDEN = "This endpoint requires a platform access token.";

	private final ObjectProvider<AccessTokenVerifier> verifier;
	private final ObjectProvider<PlatformUserLookup> users;

	public PlatformAuthenticationFilter(ObjectProvider<AccessTokenVerifier> verifier,
			ObjectProvider<PlatformUserLookup> users) {
		this.verifier = verifier;
		this.users = users;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return PROTECTED_PREFIXES.stream().noneMatch(prefix -> RequestPaths.isUnderOrPrefixedBy(request, prefix));
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		AccessTokenVerifier tokens = verifier.getIfAvailable();
		PlatformUserLookup lookup = users.getIfAvailable();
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
			DatabaseFailures.failClosed(request, response, e, "platform token verification");
			return;
		}
		if (verified.isEmpty()) {
			unauthorized(request, response);
			return;
		}
		VerifiedAccessToken token = verified.get();
		if (token.kind() != LoginKind.PLATFORM) {
			ProblemResponses.write(request, response, HttpStatus.FORBIDDEN, FORBIDDEN);
			return;
		}
		boolean live;
		try {
			live = lookup.isActiveAndNotBlocked(token.subject());
		}
		catch (RuntimeException e) {
			// A database outage is a 503, never the 401 of a refused token: the user may be perfectly valid.
			DatabaseFailures.failClosed(request, response, e, "platform user lookup");
			return;
		}
		if (!live) {
			unauthorized(request, response);
			return;
		}
		request.setAttribute(PlatformContext.ATTRIBUTE, new PlatformPrincipal(token.subject()));
		chain.doFilter(request, response);
	}

	/**
	 * Any unexpected failure while verifying is a refusal, never a pass. The one exception is a database outage
	 * (should a verifier ever consult the database): that propagates so the caller answers 503, not 401.
	 */
	private static Optional<VerifiedAccessToken> verify(AccessTokenVerifier tokens, String raw) {
		try {
			Optional<VerifiedAccessToken> result = tokens.verify(raw);
			return result == null ? Optional.empty() : result;
		} catch (RuntimeException e) {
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
