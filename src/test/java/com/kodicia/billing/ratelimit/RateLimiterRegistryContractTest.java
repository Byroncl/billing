package com.kodicia.billing.ratelimit;

import com.kodicia.billing.outbox.MutableClock;
import java.time.Instant;

/** The in-memory adapter against the shared contract (the same cases the Redis adapter must pass). */
class RateLimiterRegistryContractTest extends RateLimiterContractTest {

	@Override
	RateLimiter limiter() {
		return new RateLimiterRegistry(new MutableClock(Instant.parse("2026-05-01T12:00:00Z")), 1000,
				new InMemoryRateLimitStats());
	}
}
