package com.kodicia.billing.ratelimit;

import com.kodicia.billing.auth.ProblemResponses;
import com.kodicia.billing.ratelimit.RequestSurfaces.Surface;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

/**
 * THE 429 answer, identical for every surface: {@code application/problem+json} written by {@link ProblemResponses}
 * with the fixed detail, plus {@code Retry-After} (whole seconds, 1..3600). Nothing in it depends on the subject, the
 * bucket or the surface; the one exception is the {@code instance} field, which is the request path, except under
 * {@code /api/v1/webhooks} where it is the bare prefix because the path carries the secret endpoint key.
 *
 * <p><b>CORS.</b> The limiter runs before the widget's authentication, so there is no tenant to ask which origins are
 * allowed. For widget requests only, a request that carries exactly one well-formed {@code Origin} gets the same
 * permissive echo the CORS preflight filter already gives any well-formed origin (the answer contains nothing but this
 * fixed problem), plus {@code Access-Control-Expose-Headers: Retry-After}, so the browser lets the widget read the
 * status and the delay instead of reporting an opaque network error. No credentials are ever allowed. Every other
 * surface (server to server or the dashboard) gets no CORS header at all.
 */
final class TooManyRequests {

	static final String DETAIL = "Too many requests. Please retry later.";

	/** Only characters that can appear in a serialized origin (same shape the preflight filter accepts). */
	private static final Pattern SANE_ORIGIN = Pattern.compile("https?://[A-Za-z0-9.-]{1,253}(:[0-9]{1,5})?");

	private TooManyRequests() {
	}

	static void write(HttpServletRequest request, HttpServletResponse response, long retryAfterSeconds, Surface surface)
			throws IOException {
		response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
		if (surface == Surface.WIDGET || surface == Surface.MALFORMED) {
			echoOrigin(request, response);
		}
		HttpServletRequest described = surface == Surface.WEBHOOKS ? new FixedUri(request, RequestSurfaces.WEBHOOKS_PREFIX)
				: request;
		ProblemResponses.write(described, response, HttpStatus.TOO_MANY_REQUESTS, DETAIL);
	}

	private static void echoOrigin(HttpServletRequest request, HttpServletResponse response) {
		List<String> origins = Collections.list(request.getHeaders(HttpHeaders.ORIGIN));
		if (origins.isEmpty()) {
			return;
		}
		response.addHeader(HttpHeaders.VARY, HttpHeaders.ORIGIN);
		if (origins.size() == 1 && SANE_ORIGIN.matcher(origins.get(0)).matches()) {
			response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origins.get(0));
			response.setHeader(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, HttpHeaders.RETRY_AFTER);
		}
	}

	/** A request that reports a fixed URI, so the problem {@code instance} never echoes a secret path segment. */
	private static final class FixedUri extends HttpServletRequestWrapper {

		private final String uri;

		FixedUri(HttpServletRequest request, String uri) {
			super(request);
			this.uri = uri;
		}

		@Override
		public String getRequestURI() {
			return uri;
		}
	}
}
