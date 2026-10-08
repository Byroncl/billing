package com.kodicia.billing.ratelimit;

import com.kodicia.billing.auth.PlatformAuthenticationFilter;
import com.kodicia.billing.auth.RequestPaths;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriUtils;

/**
 * Which public surface a request belongs to, decided with EXACTLY the matchers the authentication filters use
 * ({@link RequestPaths#isUnder} for the merchant and checkout prefixes, {@link RequestPaths#isUnderOrPrefixedBy} for the
 * admin prefixes of {@link PlatformAuthenticationFilter}): the path is decoded once, {@code ;params} are dropped,
 * {@code //} collapsed, dot segments resolved and the case ignored. So a spelling that reaches an authentication filter
 * lands in the matching limiter bucket, and a spelling that the filters would not treat as protected is not limited as
 * one either. {@code RateLimitPrefixesMatchAuthFiltersTest} (in the auth package) keeps the two in step.
 *
 * <p>A malformed percent escape is protected by every authentication filter (fail closed), so it is
 * {@link Surface#MALFORMED}: the limiter applies the merchant and widget subject buckets to it, which a bypass
 * attempt with a bad escape and a random key or token would otherwise dodge.
 *
 * <p>Only {@code /actuator/**} (the health probes), {@code /v3/api-docs/**} and {@code /scalar/**} are never limited
 * ({@link Surface#EXEMPT}), and only after the protected prefixes were tested, so {@code /actuator/../api/v1/...} is
 * protected. The application serves no other static content.
 */
public final class RequestSurfaces {

	public static final String AUTH_PREFIX = "/api/v1/auth";
	public static final String MERCHANT_PREFIX = "/api/v1/merchant";
	public static final String WIDGET_PREFIX = "/api/v1/checkout";
	public static final String WEBHOOKS_PREFIX = "/api/v1/webhooks";
	/** The tenant portal; strict segment match like the merchant prefix, and disjoint from the admin {@code /api/v1/tenants}. */
	public static final String TENANT_PREFIX = "/api/v1/tenant";
	/** The very list the platform authentication filter protects (one place to add an admin area). */
	public static final List<String> ADMIN_PREFIXES = PlatformAuthenticationFilter.PROTECTED_PREFIXES;

	private static final List<String> EXEMPT_PREFIXES = List.of("/actuator", "/v3/api-docs", "/scalar");
	private static final int MAX_KEY_CHARS = 256;

	public enum Surface {
		/** {@code /api/v1/auth/**}: the login endpoints. */
		AUTH,
		/** {@code /api/v1/merchant/**}. */
		MERCHANT,
		/** {@code /api/v1/checkout/**}: the checkout widget. */
		WIDGET,
		/** {@code /api/v1/webhooks/**}: provider notifications. */
		WEBHOOKS,
		/** The admin prefixes (platform bearer token). */
		ADMIN,
		/** {@code /api/v1/tenant/**}: the tenant portal (tenant bearer token). */
		TENANT,
		/** A malformed percent escape: protected by every authentication filter. */
		MALFORMED,
		/** Health, docs: never limited. */
		EXEMPT,
		/** Anything else: only the coarse per-address bucket. */
		OTHER
	}

	private RequestSurfaces() {
	}

	public static Surface classify(HttpServletRequest request) {
		if (decoded(request) == null) {
			return Surface.MALFORMED;
		}
		if (RequestPaths.isUnder(request, AUTH_PREFIX)) {
			return Surface.AUTH;
		}
		if (RequestPaths.isUnder(request, MERCHANT_PREFIX)) {
			return Surface.MERCHANT;
		}
		if (RequestPaths.isUnder(request, WIDGET_PREFIX)) {
			return Surface.WIDGET;
		}
		if (RequestPaths.isUnder(request, WEBHOOKS_PREFIX)) {
			return Surface.WEBHOOKS;
		}
		// Strict segment match, exactly the rule of TenantAuthenticationFilter.appliesTo: /api/v1/tenant must not swallow the
		// admin prefix /api/v1/tenants (nor the other way round), so it is tested with isUnder, never isUnderOrPrefixedBy.
		if (RequestPaths.isUnder(request, TENANT_PREFIX)) {
			return Surface.TENANT;
		}
		for (String prefix : ADMIN_PREFIXES) {
			if (RequestPaths.isUnderOrPrefixedBy(request, prefix)) {
				return Surface.ADMIN;
			}
		}
		for (String prefix : EXEMPT_PREFIXES) {
			if (RequestPaths.isUnder(request, prefix)) {
				return Surface.EXEMPT;
			}
		}
		return Surface.OTHER;
	}

	/**
	 * The endpoint key of a provider notification ({@code /api/v1/webhooks/{provider}/{endpointKey}/...}), with its case
	 * (keys are case sensitive), or null when there is none, it is longer than 256 characters or the path is malformed.
	 * The path is normalized like the matchers above, except that case is kept.
	 */
	public static String webhookEndpointKey(HttpServletRequest request) {
		String path = decoded(request);
		if (path == null) {
			return null;
		}
		path = StringUtils.cleanPath(path.replaceAll(";[^/]*", "").replaceAll("/{2,}", "/"));
		while (path.startsWith("/../") || path.equals("/..")) {
			path = path.length() == 3 ? "/" : path.substring(3);
		}
		String prefix = WEBHOOKS_PREFIX + "/";
		if (!path.regionMatches(true, 0, prefix, 0, prefix.length())) {
			return null;
		}
		String[] segments = path.substring(prefix.length()).split("/", -1); // {provider}, {endpointKey}, ...
		if (segments.length < 2 || segments[1].isEmpty() || segments[1].length() > MAX_KEY_CHARS) {
			return null;
		}
		return segments[1];
	}

	/** The request path without the context path, percent-decoded once; null for a malformed escape. */
	private static String decoded(HttpServletRequest request) {
		String path = request.getRequestURI();
		String context = request.getContextPath();
		if (StringUtils.hasLength(context) && path.startsWith(context)) {
			path = path.substring(context.length());
		}
		try {
			return UriUtils.decode(path, StandardCharsets.UTF_8);
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}
}
