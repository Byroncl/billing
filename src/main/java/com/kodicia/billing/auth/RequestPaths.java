package com.kodicia.billing.auth;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriUtils;

/** Fail-closed path matching so URL variants cannot bypass an authentication filter. */
final class RequestPaths {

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
	static boolean isUnder(HttpServletRequest request, String prefix) {
		String path = decoded(request);
		if (path == null) {
			return true; // malformed escape: treat as protected
		}
		path = path.replaceAll(";[^/]*", "").replaceAll("/{2,}", "/");
		path = StringUtils.cleanPath(path).toLowerCase(Locale.ROOT);
		return path.equals(prefix) || path.startsWith(prefix + "/");
	}
}
