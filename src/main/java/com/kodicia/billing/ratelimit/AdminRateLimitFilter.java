package com.kodicia.billing.ratelimit;

import com.kodicia.billing.auth.PlatformContext;
import com.kodicia.billing.auth.PlatformPrincipal;
import com.kodicia.billing.ratelimit.RateLimiterRegistry.Decision;
import com.kodicia.billing.ratelimit.RateLimiterRegistry.Probe;
import com.kodicia.billing.ratelimit.RequestSurfaces.Surface;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The per platform user limiter of the admin API. It runs AFTER {@code PlatformAuthenticationFilter}, which is what
 * identifies the user, so a request that was not authenticated never reaches it (the platform filter answered 401 or
 * 403 itself) and only counts in the per-address buckets of {@link RateLimitFilter}. The subject is the token's user
 * id, hashed. Fail open like {@link RateLimitFilter}.
 */
public class AdminRateLimitFilter extends AbstractRateLimitFilter {

	public AdminRateLimitFilter(RateLimiterRegistry registry, RateLimitProperties properties, SubjectHasher hasher,
			FailOpenReporter failOpen) {
		super(registry, properties, hasher, failOpen);
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !(request.getAttribute(PlatformContext.ATTRIBUTE) instanceof PlatformPrincipal)
				|| RequestSurfaces.classify(request) != Surface.ADMIN;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		Decision decision = null;
		try {
			PlatformPrincipal principal = (PlatformPrincipal) request.getAttribute(PlatformContext.ATTRIBUTE);
			List<Probe> charge = new ArrayList<>(1);
			add(charge, RateLimitBuckets.ADMIN_USER, hasher.hash(principal.publicId().toString()),
					properties.adminUser());
			decision = registry.acquire(charge, List.of());
		}
		catch (RuntimeException e) {
			failOpen.report(e);
		}
		if (decision != null && !decision.allowed()) {
			reject(request, response, decision.retryAfterSeconds(), Surface.ADMIN);
			return;
		}
		chain.doFilter(request, response);
	}
}
