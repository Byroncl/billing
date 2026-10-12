package com.kodicia.billing.ratelimit;

import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code kodicia.ratelimit.redis.*}: where the shared buckets live and what to do when that place does not answer. Read only
 * when {@code kodicia.ratelimit.store=redis}.
 *
 * @param url Redis URL ({@code redis://host:port[/db]}, {@code rediss://} for TLS); never put the password in it
 * @param password the Redis {@code requirepass}; empty = none. Never part of {@link #toString()}
 * @param commandTimeout how long one limiter call may wait for Redis; short on purpose, a slow Redis must not slow the API
 * @param connectTimeout how long a connection attempt may take
 * @param backoff how long the limiter stays degraded after an error before it asks Redis again
 * @param keyPrefix the namespace of every key ({@code <prefix>:<bucket>:<hashedSubject>})
 * @param failurePolicy per bucket name (see {@link RateLimitBuckets}): what to do while Redis is unavailable; absent = {@link
 *        FailurePolicy#LOCAL}
 */
@ConfigurationProperties(prefix = "kodicia.ratelimit.redis")
public record RedisRateLimitProperties(@DefaultValue("redis://localhost:6379") String url,
		@DefaultValue("") String password, @DefaultValue("100ms") Duration commandTimeout,
		@DefaultValue("500ms") Duration connectTimeout, @DefaultValue("5s") Duration backoff,
		@DefaultValue("kodicia:rl") String keyPrefix, @DefaultValue Map<String, FailurePolicy> failurePolicy) {

	/** What a bucket family does while Redis is unavailable. */
	public enum FailurePolicy {
		/** The in-process limiter of the instance decides (the pre-Redis behaviour: each instance enforces its own limit). */
		LOCAL,
		/** The request is refused with 429 and a {@code Retry-After} of the backoff: no request is served without the shared limit. */
		CLOSED
	}

	public RedisRateLimitProperties {
		if (url == null || url.isBlank()) {
			throw new IllegalArgumentException("kodicia.ratelimit.redis.url must not be blank");
		}
		password = password == null ? "" : password;
		requirePositive("command-timeout", commandTimeout);
		requirePositive("connect-timeout", connectTimeout);
		requirePositive("backoff", backoff);
		if (keyPrefix == null || keyPrefix.isBlank()) {
			throw new IllegalArgumentException("kodicia.ratelimit.redis.key-prefix must not be blank");
		}
		failurePolicy = failurePolicy == null ? Map.of() : Map.copyOf(failurePolicy);
	}

	/** The defaults, for code that builds the limiter without Spring. */
	public static RedisRateLimitProperties defaults() {
		return new RedisRateLimitProperties("redis://localhost:6379", "", Duration.ofMillis(100),
				Duration.ofMillis(500), Duration.ofSeconds(5), "kodicia:rl", Map.of());
	}

	public RedisRateLimitProperties withFailurePolicy(Map<String, FailurePolicy> policies) {
		return new RedisRateLimitProperties(url, password, commandTimeout, connectTimeout, backoff, keyPrefix, policies);
	}

	/** The policy of a bucket family ({@link FailurePolicy#LOCAL} unless configured). */
	public FailurePolicy policyFor(String bucket) {
		return failurePolicy.getOrDefault(bucket, FailurePolicy.LOCAL);
	}

	private static void requirePositive(String name, Duration value) {
		if (value == null || value.isZero() || value.isNegative()) {
			throw new IllegalArgumentException("kodicia.ratelimit.redis." + name + " must be positive");
		}
	}

	/** Everything but the password. */
	@Override
	public String toString() {
		return "RedisRateLimitProperties[url=" + url + ", password=" + (password.isBlank() ? "unset" : "set")
				+ ", commandTimeout=" + commandTimeout + ", connectTimeout=" + connectTimeout + ", backoff=" + backoff
				+ ", keyPrefix=" + keyPrefix + ", failurePolicy=" + failurePolicy + "]";
	}
}
