package com.kodicia.billing.ratelimit;

import com.kodicia.billing.ratelimit.RateLimiterRegistry.Decision;
import com.kodicia.billing.ratelimit.RateLimiterRegistry.Probe;
import java.util.List;

/**
 * What the limiter filters need from a limiter, whatever keeps the buckets: the in-memory {@link RateLimiterRegistry} (one
 * instance's own buckets, the default) or the {@link RedisRateLimiter} (buckets shared by every instance). Both give the same
 * answers for the same sequence of calls; only the place where the buckets live differs.
 */
public interface RateLimiter {

	/**
	 * Takes one token from every {@code charge} bucket provided that every {@code charge} and {@code check} bucket has one;
	 * otherwise takes nothing. The retry delay is the longest wait among the empty buckets.
	 */
	Decision acquire(List<Probe> charge, List<Probe> check);

	/** Takes one token if there is one (no decision, no rollback): the late charge of {@code merchant-invalid-ip}. */
	boolean charge(Probe probe);

	/** Gives one token back to the bucket if it still exists (never above its capacity). */
	void refund(Probe probe);
}
