package com.kodicia.billing.ratelimit;

import java.util.Locale;

/** Where the rate limit buckets live ({@code kodicia.ratelimit.store}). */
public enum RateLimitStore {
	/** Each instance keeps its own buckets (the default): N instances grant N times the configured rate. */
	MEMORY,
	/** Every instance draws from the same buckets in Redis. */
	REDIS;

	/** @throws IllegalArgumentException for anything but {@code memory} or {@code redis} (the value is not echoed back whole) */
	static RateLimitStore parse(String value) {
		String normalized = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
		return switch (normalized) {
			case "", "memory" -> MEMORY;
			case "redis" -> REDIS;
			default -> throw new IllegalArgumentException("kodicia.ratelimit.store must be 'memory' or 'redis'");
		};
	}
}
