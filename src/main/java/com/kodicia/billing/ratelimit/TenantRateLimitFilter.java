package com.kodicia.billing.ratelimit;

import com.kodicia.billing.auth.TenantContext;
import com.kodicia.billing.auth.TenantPrincipal;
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
 * The per tenant user limiter of the tenant portal. It runs AFTER {@code TenantAuthenticationFilter}, which is what identifies
 * the user, so a request that was not authenticated never reaches it (the tenant filter answered 401 or 403 itself) and only
 * counts in the per-address bucket of {@link RateLimitFilter}, which charges every non-exempt request including the tenant
 * surface. The subject is the token's user public id, hashed like every other subject. Fail open like {@link RateLimitFilter}.
 */
public class TenantRateLimitFilter extends AbstractRateLimitFilter {

	public TenantRateLimitFilter(RateLimiterRegistry registry, RateLimitProperties properties, SubjectHasher hasher,
			FailOpenReporter failOpen) {
		super(registry, properties, hasher, failOpen);
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !(request.getAttribute(TenantContext.ATTRIBUTE) instanceof TenantPrincipal)
				|| RequestSurfaces.classify(request) != Surface.TENANT;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		Decision decision = null;
		try {
			TenantPrincipal principal = (TenantPrincipal) request.getAttribute(TenantContext.ATTRIBUTE);
			List<Probe> charge = new ArrayList<>(1);
			add(charge, RateLimitBuckets.TENANT_USER, hasher.hash(principal.publicId().toString()), properties.tenantUser());
			decision = registry.acquire(charge, List.of());
		}
		catch (RuntimeException e) {
			failOpen.report(e);
		}
		if (decision != null && !decision.allowed()) {
			reject(request, response, decision.retryAfterSeconds(), Surface.TENANT);
			return;
		}
		chain.doFilter(request, response);
	}
}
