package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.MutableClock;
import com.kodicia.billing.ratelimit.RateLimiterRegistry.Probe;
import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

class RateLimitSweeperTest {

	@Test
	void aRunEvictsTheIdleBucketsAndLogsNothingWhenAllIsWell() {
		MutableClock clock = new MutableClock(Instant.parse("2026-05-01T12:00:00Z"));
		RateLimiterRegistry registry = new RateLimiterRegistry(clock, 100, new InMemoryRateLimitStats());
		registry.acquire(List.of(new Probe("ip", "h1", 60, 5), new Probe("ip", "h2", 60, 5)), List.of());
		List<String> warnings = new ArrayList<>();
		RateLimitSweeper sweeper = new RateLimitSweeper(registry, warnings::add);

		sweeper.sweep();
		assertThat(registry.size()).isEqualTo(2); // still recovering

		clock.advance(Duration.ofSeconds(10));
		sweeper.sweep();

		assertThat(registry.size()).isZero();
		assertThat(warnings).isEmpty();
	}

	@Test
	void aFailureIsOneShortWarnWithTheClassNameOnlyAndNeverEscapesToTheSchedulerThread() {
		RateLimiterRegistry broken = new RateLimiterRegistry(new MutableClock(Instant.now()), 100,
				new InMemoryRateLimitStats()) {
			@Override
			public int sweep() {
				throw new IllegalStateException("secret subject alice@example.com");
			}
		};
		List<String> warnings = new ArrayList<>();

		new RateLimitSweeper(broken, warnings::add).sweep();

		assertThat(warnings).hasSize(1);
		assertThat(warnings.get(0)).contains("IllegalStateException").doesNotContain("alice").doesNotContain("secret");
	}

	@Test
	void theRunIsScheduledWithTheConfigurableIntervalLikeTheOutboxSchedulers() throws Exception {
		Method sweep = RateLimitSweeper.class.getMethod("sweep");

		Scheduled scheduled = sweep.getAnnotation(Scheduled.class);

		assertThat(scheduled).isNotNull();
		assertThat(scheduled.fixedDelayString()).isEqualTo("${kodicia.ratelimit.sweep-interval-ms:30000}");
	}
}
