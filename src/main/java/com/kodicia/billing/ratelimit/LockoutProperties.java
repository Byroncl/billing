package com.kodicia.billing.ratelimit;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code kodicia.ratelimit.lockout.*}: the durable login lockout policy of a (login kind, account, client address) pair.
 * It is active only when {@code kodicia.ratelimit.enabled} is ALSO true.
 *
 * @param enabled         the lockout's own switch
 * @param maxFailures     failures inside one {@code window} that lock the pair
 * @param window          the failure counter restarts when this long passed since the first failure of the window
 * @param duration        the first lock lasts this long; every repeated lockout doubles it
 * @param maxDuration     the doubling stops here
 * @param retention       a pair idle for this long is deleted by the clean-up, and a pair whose last lock is this old
 *                        starts over at {@code duration} (the lockout memory is forgotten)
 * @param cleanupEnabled  whether the scheduled clean-up runs (off in tests, which call it directly)
 * @param cleanupIntervalMs delay between two clean-up runs
 */
@ConfigurationProperties(prefix = "kodicia.ratelimit.lockout")
public record LockoutProperties(@DefaultValue("true") boolean enabled, @DefaultValue("5") int maxFailures,
		@DefaultValue("15m") Duration window, @DefaultValue("15m") Duration duration,
		@DefaultValue("1h") Duration maxDuration, @DefaultValue("24h") Duration retention,
		@DefaultValue("true") boolean cleanupEnabled, @DefaultValue("3600000") long cleanupIntervalMs) {

	static final int MIN_CLEANUP_INTERVAL_MS = 10;

	public LockoutProperties {
		if (maxFailures < 1) {
			throw new IllegalArgumentException("kodicia.ratelimit.lockout.max-failures must be at least 1");
		}
		requirePositive("window", window);
		requirePositive("duration", duration);
		requirePositive("max-duration", maxDuration);
		requirePositive("retention", retention);
		if (maxDuration.compareTo(duration) < 0) {
			throw new IllegalArgumentException("kodicia.ratelimit.lockout.max-duration must not be below duration");
		}
		if (retention.compareTo(maxDuration) < 0) {
			throw new IllegalArgumentException("kodicia.ratelimit.lockout.retention must not be below max-duration");
		}
		if (cleanupIntervalMs < MIN_CLEANUP_INTERVAL_MS) {
			throw new IllegalArgumentException("kodicia.ratelimit.lockout.cleanup-interval-ms must be at least "
					+ MIN_CLEANUP_INTERVAL_MS);
		}
	}

	private static void requirePositive(String name, Duration value) {
		if (value == null || value.isZero() || value.isNegative()) {
			throw new IllegalArgumentException("kodicia.ratelimit.lockout." + name + " must be positive");
		}
	}

	/** The documented policy: 5 failures in 15 minutes lock for 15 minutes, doubling up to 1 hour, remembered 24 hours. */
	public static LockoutProperties defaults() {
		return new LockoutProperties(true, 5, Duration.ofMinutes(15), Duration.ofMinutes(15), Duration.ofHours(1),
				Duration.ofHours(24), true, 3_600_000L);
	}

	/** The same policy with the scheduled clean-up switched on or off. */
	public LockoutProperties withCleanupEnabled(boolean value) {
		return new LockoutProperties(enabled, maxFailures, window, duration, maxDuration, retention, value,
				cleanupIntervalMs);
	}
}
