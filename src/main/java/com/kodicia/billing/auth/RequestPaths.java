package com.kodicia.billing.auth;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriUtils;

/** Fail-closed path matching so URL variants cannot bypass an authentication filter. */
final class RequestPaths {

	private RequestPaths() {
	}

	/** True when the request targets {@code prefix} or anything under it, after normalization. */
	static boolean isUnder(HttpServletRequest request, String prefix) {
		String path = request.getRequestURI();
		String context = request.getContextPath();
		if (StringUtils.hasLength(context) && path.startsWith(context)) {
			path = path.substring(context.length());
		}
		try {
			path = UriUtils.decode(path, java.nio.charset.StandardCharsets.UTF_8);
		} catch (IllegalArgumentException e) {
			return true; // malformed escape: treat as protected
		}
		path = path.replaceAll(";[^/]*", "").replaceAll("/{2,}", "/");
		path = StringUtils.cleanPath(path).toLowerCase(Locale.ROOT);
		return path.equals(prefix) || path.startsWith(prefix + "/");
	}
}
