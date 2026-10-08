package com.kodicia.billing.ratelimit;

import com.kodicia.billing.auth.ApiKeyAuthenticationFilter;
import com.kodicia.billing.auth.CheckoutTokenFilter;
import com.kodicia.billing.auth.RequestPaths;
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
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

/**
 * The limiter that runs BEFORE every authentication filter, so a limited request never costs a database lookup: it
 * charges the buckets of the request's surface (see {@link RequestSurfaces}) and answers 429 when any is empty (all
 * charged buckets are consumed or none, see {@link RateLimiterRegistry#acquire}).
 *
 * <ul>
 * <li>every non-exempt request: {@code ip} (per client address);</li>
 * <li>{@code /api/v1/auth/**}: {@code login-ip};</li>
 * <li>{@code /api/v1/merchant/**}: {@code merchant-key} (hash of the {@code X-API-Key}, BEFORE the lookup) and, for
 * {@code POST .../checkout-sessions}, {@code merchant-create-session}. {@code merchant-invalid-ip} is only CHECKED
 * before the lookup and charged afterwards when the authentication filter answered 401 (a missing, blank or oversized
 * key is invalid for certain, so it is charged at once);</li>
 * <li>{@code /api/v1/checkout/**}: {@code widget-token} (hash of the {@code X-Checkout-Token}; never for a CORS
 * preflight, which has none) and {@code widget-ip};</li>
 * <li>{@code /api/v1/webhooks/**}: {@code webhook-key} (the endpoint key in the path) and {@code webhook-ip};</li>
 * <li>a malformed escape: the merchant and widget rules together (every authentication filter protects it);</li>
 * <li>admin paths: only {@code ip} here; the per-user bucket is {@link AdminRateLimitFilter}'s, after authentication;</li>
 * <li>tenant portal paths ({@code /api/v1/tenant/**}): only {@code ip} here; the per-user bucket is
 * {@link TenantRateLimitFilter}'s, after authentication.</li>
 * </ul>
 *
 * <p>Fail open: if anything in the limiter throws, the failure is reported once a minute (class name only) and the
 * request goes through untouched; a failure of the chain itself is never swallowed.
 */
public class RateLimitFilter extends AbstractRateLimitFilter {

	/** Longest API key or checkout token the authentication filters accept; anything else is invalid for certain. */
	public static final int MAX_SUBJECT_LENGTH = 256;

	public RateLimitFilter(RateLimiterRegistry registry, RateLimitProperties properties, SubjectHasher hasher,
			FailOpenReporter failOpen) {
		super(registry, properties, hasher, failOpen);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		Plan plan = null;
		try {
			plan = plan(request);
		}
		catch (RuntimeException e) {
			failOpen.report(e);
		}
		if (plan != null && plan.decision() != null && !plan.decision().allowed()) {
			reject(request, response, plan.decision().retryAfterSeconds(), plan.surface());
			return;
		}
		chain.doFilter(request, response);
		if (plan != null && plan.invalidKeyProbe() != null && response.getStatus() == HttpStatus.UNAUTHORIZED.value()) {
			try {
				registry.charge(plan.invalidKeyProbe());
			}
			catch (RuntimeException e) {
				failOpen.report(e);
			}
		}
	}

	/** What to do after the chain: the decision (null for an exempt request) and the late charge of an invalid key. */
	private record Plan(Surface surface, Decision decision, Probe invalidKeyProbe) {
	}

	private Plan plan(HttpServletRequest request) {
		Surface surface = RequestSurfaces.classify(request);
		if (surface == Surface.EXEMPT) {
			return null;
		}
		String address = clientAddressHash(request);
		List<Probe> charge = new ArrayList<>();
		List<Probe> check = new ArrayList<>();
		Probe lateCharge = null;
		add(charge, RateLimitBuckets.IP, address, properties.ip());

		if (surface == Surface.AUTH) {
			add(charge, RateLimitBuckets.LOGIN_IP, address, properties.loginIp());
		}
		if (surface == Surface.MERCHANT || surface == Surface.MALFORMED) {
			String key = subject(request.getHeader(ApiKeyAuthenticationFilter.HEADER));
			if (key == null) {
				// No usable key: the authentication filter will answer 401 for certain, so it is an invalid attempt now.
				add(charge, RateLimitBuckets.MERCHANT_INVALID_IP, address, properties.merchantInvalidIp());
			}
			else {
				String keyHash = hasher.hash(key);
				add(charge, RateLimitBuckets.MERCHANT_KEY, keyHash, properties.merchantKey());
				if (surface == Surface.MERCHANT && isCheckoutSessionCreation(request)) {
					add(charge, RateLimitBuckets.MERCHANT_CREATE_SESSION, keyHash, properties.merchantCreateSession());
				}
				List<Probe> invalid = new ArrayList<>(1);
				add(invalid, RateLimitBuckets.MERCHANT_INVALID_IP, address, properties.merchantInvalidIp());
				if (!invalid.isEmpty()) {
					check.add(invalid.get(0));
					lateCharge = invalid.get(0);
				}
			}
		}
		if (surface == Surface.WIDGET || surface == Surface.MALFORMED) {
			String token = HttpMethod.OPTIONS.matches(request.getMethod()) ? null
					: subject(request.getHeader(CheckoutTokenFilter.HEADER));
			if (token != null) {
				add(charge, RateLimitBuckets.WIDGET_TOKEN, hasher.hash(token), properties.widgetToken());
			}
			add(charge, RateLimitBuckets.WIDGET_IP, address, properties.widgetIp());
		}
		if (surface == Surface.WEBHOOKS) {
			String endpointKey = RequestSurfaces.webhookEndpointKey(request);
			if (endpointKey != null) {
				add(charge, RateLimitBuckets.WEBHOOK_KEY, hasher.hash(endpointKey), properties.webhookKey());
			}
			add(charge, RateLimitBuckets.WEBHOOK_IP, address, properties.webhookIp());
		}
		return new Plan(surface, registry.acquire(charge, check), lateCharge);
	}

	/** The stripped header value the authentication filters would look up, or null when they would refuse it at once. */
	private static String subject(String raw) {
		if (raw == null || raw.isBlank() || raw.length() > MAX_SUBJECT_LENGTH) {
			return null;
		}
		return raw.strip();
	}

	private static boolean isCheckoutSessionCreation(HttpServletRequest request) {
		return HttpMethod.POST.matches(request.getMethod())
				&& RequestPaths.isUnder(request, RequestSurfaces.MERCHANT_PREFIX + "/checkout-sessions");
	}
}
