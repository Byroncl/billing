package com.kodicia.billing.ratelimit;

import java.util.function.Consumer;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Evicts the idle buckets (the ones that are full again) on a schedule. Not created at all when the limiter or
 * {@code kodicia.ratelimit.sweep-enabled} is off, and scheduling is enabled by its own configuration, so it works
 * whether or not the outbox schedulers are enabled (tests switch it off).
 */
public class RateLimitSweeper {

	private final RateLimiterRegistry registry;
	private final Consumer<String> warn;

	public RateLimitSweeper(RateLimiterRegistry registry, Consumer<String> warn) {
		this.registry = registry;
		this.warn = warn;
	}

	@Scheduled(fixedDelayString = "${kodicia.ratelimit.sweep-interval-ms:30000}")
	public void sweep() {
		try {
			registry.sweep();
		}
		catch (RuntimeException e) {
			// Never lets the scheduler thread die: at most one short line per run, class name only, no stack trace.
			warn.accept("Rate limit sweep failed: " + e.getClass().getSimpleName());
		}
	}
}
