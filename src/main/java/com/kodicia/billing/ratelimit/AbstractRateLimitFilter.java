package com.kodicia.billing.ratelimit;

import com.kodicia.billing.ratelimit.RateLimitProperties.Limit;
import com.kodicia.billing.ratelimit.RateLimiterRegistry.Probe;
import com.kodicia.billing.ratelimit.RequestSurfaces.Surface;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.web.filter.OncePerRequestFilter;

/** What the two limiter filters share: the collaborators, the client address and the 429 answer. */
abstract class AbstractRateLimitFilter extends OncePerRequestFilter {

	protected final RateLimiterRegistry registry;
	protected final RateLimitProperties properties;
	protected final SubjectHasher hasher;
	protected final FailOpenReporter failOpen;

	AbstractRateLimitFilter(RateLimiterRegistry registry, RateLimitProperties properties, SubjectHasher hasher,
			FailOpenReporter failOpen) {
		this.registry = registry;
		this.properties = properties;
		this.hasher = hasher;
		this.failOpen = failOpen;
	}

	/**
	 * The hashed client address: the container's remote address ONLY. {@code X-Forwarded-For}, {@code Forwarded},
	 * {@code X-Real-IP} and friends are never read here (they are spoofable); behind a proxy the deployment sets
	 * {@code server.forward-headers-strategy} so the container itself resolves the real client.
	 */
	protected String clientAddressHash(HttpServletRequest request) {
		String address = request.getRemoteAddr();
		return hasher.hash(address == null || address.isBlank() ? "unknown" : address);
	}

	/** Adds the probe when the limit is active ({@code per-minute=0} switches that one limit off). */
	protected void add(List<Probe> probes, String bucket, String subjectHash, Limit limit) {
		if (limit.active()) {
			probes.add(new Probe(bucket, subjectHash, limit.perMinute(), limit.burst()));
		}
	}

	protected void reject(HttpServletRequest request, HttpServletResponse response, long retryAfterSeconds,
			Surface surface) throws IOException {
		TooManyRequests.write(request, response, retryAfterSeconds, surface);
	}
}
