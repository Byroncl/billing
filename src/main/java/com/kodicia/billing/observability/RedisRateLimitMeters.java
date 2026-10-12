package com.kodicia.billing.observability;

import com.kodicia.billing.ratelimit.RedisRateLimitProperties.FailurePolicy;
import com.kodicia.billing.ratelimit.RedisRateLimiter;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Exports the health of the shared (Redis) rate limiter by reading the live {@link RedisRateLimiter} bean. Nothing is
 * registered while the limiter runs in memory ({@code kodicia.ratelimit.store=memory}, the default).
 *
 * <ul>
 * <li>{@code kodicia_ratelimit_redis_errors_total}: Redis calls that failed (each opens the circuit for the backoff).</li>
 * <li>{@code kodicia_ratelimit_redis_fallbacks_total{policy}}: calls answered WITHOUT Redis, by the policy that answered
 * them ({@code local}: the in-process limiter, {@code closed}: refused). Both label values come from a closed set.</li>
 * <li>{@code kodicia_ratelimit_redis_degraded}: 1 while the circuit is open, otherwise 0.</li>
 * </ul>
 */
@Component
public class RedisRateLimitMeters implements MeterBinder {

	public static final String ERRORS = "kodicia.ratelimit.redis.errors";
	public static final String FALLBACKS = "kodicia.ratelimit.redis.fallbacks";
	public static final String DEGRADED = "kodicia.ratelimit.redis.degraded";

	private final ObjectProvider<RedisRateLimiter> limiter;

	public RedisRateLimitMeters(ObjectProvider<RedisRateLimiter> limiter) {
		this.limiter = limiter;
	}

	@Override
	public void bindTo(MeterRegistry registry) {
		RedisRateLimiter source = limiter.getIfAvailable();
		if (source == null) {
			return;
		}
		FunctionCounter.builder(ERRORS, source, RedisRateLimiter::errors)
				.description("Failed calls to the Redis rate limiter store").register(registry);
		for (FailurePolicy policy : FailurePolicy.values()) {
			FunctionCounter.builder(FALLBACKS, source, s -> s.fallbacks(policy))
					.description("Rate limit decisions taken without Redis, by failure policy")
					.tag("policy", policy.name().toLowerCase(java.util.Locale.ROOT)).register(registry);
		}
		Gauge.builder(DEGRADED, source, s -> s.isDegraded() ? 1 : 0)
				.description("1 while the shared rate limiter is degraded (Redis unavailable)").register(registry);
	}
}
