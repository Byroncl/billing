package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.kodicia.billing.outbox.MutableClock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** With the sweep switched on (as in production) the scheduler really runs and frees the idle buckets. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = { "kodicia.ratelimit.enabled=true", "kodicia.ratelimit.sweep-enabled=true",
		"kodicia.ratelimit.sweep-interval-ms=50" })
@Import(RateLimitSweepSchedulerTest.Config.class)
class RateLimitSweepSchedulerTest {

	@TestConfiguration
	static class Config {

		@Bean
		@Primary
		MutableClock sweepTestClock() {
			return new MutableClock(Instant.parse("2026-05-01T12:00:00Z"));
		}
	}

	@Autowired
	MockMvc mvc;
	@Autowired
	RateLimiterRegistry registry;
	@Autowired
	MutableClock clock;
	@Autowired
	RateLimitSweeper sweeper;

	@Test
	void theScheduledSweepEvictsBucketsThatAreFullAgain() throws Exception {
		registry.clear();
		for (int i = 0; i < 5; i++) {
			mvc.perform(get("/api/v1/unknown/x").with(request -> {
				request.setRemoteAddr("198.51.100." + (int) (Math.random() * 200));
				return request;
			}));
		}
		assertThat(registry.size()).isGreaterThan(0);

		clock.advance(Duration.ofMinutes(10));

		long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
		while (registry.size() > 0 && System.nanoTime() < deadline) {
			Thread.sleep(25);
		}
		assertThat(registry.size()).as("the scheduled sweep ran").isZero();
		assertThat(sweeper).isNotNull();
	}
}
