package com.kodicia.billing.auth;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriUtils;

/**
 * Fail-closed path matching so URL variants cannot bypass an authentication filter. {@link #isUnder} and
 * {@link #isUnderOrPrefixedBy} are public because the rate limiter classifies requests with exactly the same rules.
 */
public final class RequestPaths {

	private RequestPaths() {
	}

	/**
	 * True only when the request targets exactly {@code exactPath}: after dropping the context path, percent-decoding
	 * once and removing {@code ;params} (the way Spring MVC resolves the handler), the path must equal it literally.
	 * Deliberately stricter than {@link #isUnder}: any case difference, empty segment ({@code //}), trailing slash or
	 * dot segment ({@code .}, {@code ..}) is NOT a match, and a malformed escape is not a match (fail closed).
	 */
	static boolean isExactly(HttpServletRequest request, String exactPath) {
		String path = decoded(request);
		if (path == null) {
			return false;
		}
		path = path.replaceAll(";[^/]*", "");
		if (path.contains("//")) {
			return false;
		}
		for (String segment : path.split("/", -1)) {
			if (segment.equals(".") || segment.equals("..")) {
				return false;
			}
		}
		return path.equals(exactPath);
	}

	/** Request path without the context path and percent-decoded once, or null for a malformed escape. */
	private static String decoded(HttpServletRequest request) {
		String path = request.getRequestURI();
		String context = request.getContextPath();
		if (StringUtils.hasLength(context) && path.startsWith(context)) {
			path = path.substring(context.length());
		}
		try {
			return UriUtils.decode(path, java.nio.charset.StandardCharsets.UTF_8);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	/** True when the request targets {@code prefix} or anything under it, after normalization. */
	public static boolean isUnder(HttpServletRequest request, String prefix) {
		String path = normalized(request);
		if (path == null) {
			return true; // malformed escape: treat as protected
		}
		return path.equals(prefix) || path.startsWith(prefix + "/");
	}

	/**
	 * Fail-closed superset of {@link #isUnder}: also true when the normalized path merely BEGINS with the prefix text
	 * ({@code /api/v1/tenantsX}, a trailing control character, ...). Used by the platform filter so that no spelling
	 * that a container or handler mapping could still resolve to an admin endpoint escapes authentication. The price
	 * is a 401 instead of a 404 for a few nonexistent look-alike paths, which is the safe side to err on.
	 */
	public static boolean isUnderOrPrefixedBy(HttpServletRequest request, String prefix) {
		String path = normalized(request);
		return path == null || path.startsWith(prefix);
	}

	/** Decoded once, {@code ;params} removed, empty segments collapsed, dot segments resolved, lowercased; null if malformed. */
	private static String normalized(HttpServletRequest request) {
		String path = decoded(request);
		if (path == null) {
			return null;
		}
		path = StringUtils.cleanPath(path.replaceAll(";[^/]*", "").replaceAll("/{2,}", "/"));
		// cleanPath keeps ".." segments that climb above the root ("/../api/v1/x"); a proxy that resolves them the
		// RFC 3986 way would land on "/api/v1/x", so they are dropped here too (the safe, stricter reading).
		while (path.startsWith("/../") || path.equals("/..")) {
			path = path.length() == 3 ? "/" : path.substring(3);
		}
		return path.toLowerCase(Locale.ROOT);
	}
}
