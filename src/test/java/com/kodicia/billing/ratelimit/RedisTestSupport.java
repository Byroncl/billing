package com.kodicia.billing.ratelimit;

import org.testcontainers.containers.GenericContainer;

/**
 * One throwaway Redis container for the {@code postgres} test group (JVM singleton, random host port, password required like in
 * the compose stack). Testcontainers' Ryuk sidecar removes it when the JVM ends. Only classes tagged {@code postgres}
 * reference it, so the default run never needs Docker.
 */
final class RedisTestSupport {

	/** Pinned on purpose (never a floating tag). */
	static final String IMAGE = "redis:7.4.11-alpine";
	static final String PASSWORD = "it-redis-password";

	private static GenericContainer<?> container;

	private RedisTestSupport() {
	}

	static synchronized GenericContainer<?> container() {
		if (container == null) {
			GenericContainer<?> c = newContainer();
			c.start();
			container = c;
		}
		return container;
	}

	/** A new, not yet started container with the same settings (for tests that stop it). */
	static GenericContainer<?> newContainer() {
		return new GenericContainer<>(IMAGE).withExposedPorts(6379).withCommand("redis-server", "--requirepass", PASSWORD,
				"--save", "", "--appendonly", "no");
	}

	static String url(GenericContainer<?> c) {
		return "redis://" + c.getHost() + ":" + c.getMappedPort(6379);
	}

	static RedisRateLimitProperties properties(GenericContainer<?> c) {
		return new RedisRateLimitProperties(url(c), PASSWORD, java.time.Duration.ofMillis(500),
				java.time.Duration.ofSeconds(2), java.time.Duration.ofSeconds(5), "kodicia:rl", java.util.Map.of());
	}
}
