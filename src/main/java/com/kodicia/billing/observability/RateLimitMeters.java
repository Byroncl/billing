package com.kodicia.billing.observability;

import com.kodicia.billing.ratelimit.RateLimitBuckets;
import com.kodicia.billing.ratelimit.RateLimitStats;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Exports the rate limiter's and the login lockout's counters (T39d) by reading the live {@link RateLimitStats} bean, so
 * the limiter itself is untouched and nothing is incremented twice.
 *
 * <ul>
 * <li>{@code kodicia_ratelimit_requests_total{bucket,result}}: one series per bucket name of {@link RateLimitBuckets}
 * (plus {@code login-lockout}) and result {@code allowed|limited}. Both come from closed sets in code; never a key, an
 * address, an e-mail or a tenant.</li>
 * <li>{@code kodicia_login_lockouts_started_total}: how often an (account, address) pair reached the failure threshold
 * and was locked. No labels.</li>
 * </ul>
 * All series exist from the first scrape (value zero), so a ratio or a rate alert never sees a missing series.
 */
@Component
public class RateLimitMeters implements MeterBinder {

	public static final String REQUESTS = "kodicia.ratelimit.requests";
	public static final String LOCKOUTS_STARTED = "kodicia.login.lockouts.started";

	/** The closed set of {@code bucket} label values. */
	static final List<String> BUCKETS = buckets();

	private final ObjectProvider<RateLimitStats> stats;

	public RateLimitMeters(ObjectProvider<RateLimitStats> stats) {
		this.stats = stats;
	}

	@Override
	public void bindTo(MeterRegistry registry) {
		RateLimitStats source = stats.getIfAvailable();
		if (source == null) {
			return;
		}
		for (String bucket : BUCKETS) {
			FunctionCounter.builder(REQUESTS, source, s -> s.allowed(bucket))
					.description("Requests seen by a rate-limit bucket, by result").tags("bucket", bucket, "result", "allowed")
					.register(registry);
			FunctionCounter.builder(REQUESTS, source, s -> s.limited(bucket))
					.description("Requests seen by a rate-limit bucket, by result").tags("bucket", bucket, "result", "limited")
					.register(registry);
		}
		FunctionCounter.builder(LOCKOUTS_STARTED, source, s -> s.allowed(RateLimitBuckets.LOGIN_LOCKOUT_STARTED))
				.description("Login lockouts started (an account and address pair reached the failure threshold)")
				.register(registry);
	}

	private static List<String> buckets() {
		List<String> all = new ArrayList<>(RateLimitBuckets.ALL);
		all.add(RateLimitBuckets.LOGIN_LOCKOUT);
		return List.copyOf(all);
	}
}
