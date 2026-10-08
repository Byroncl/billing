package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.ratelimit.RateLimitStats.Counts;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class InMemoryRateLimitStatsTest {

	@Test
	void countersArePerBucketNameAndStartAtZero() {
		InMemoryRateLimitStats stats = new InMemoryRateLimitStats();

		assertThat(stats.allowed("ip")).isZero();
		assertThat(stats.limited("ip")).isZero();

		stats.recordAllowed("ip");
		stats.recordAllowed("ip");
		stats.recordLimited("ip");
		stats.recordAllowed("login-ip");

		assertThat(stats.allowed("ip")).isEqualTo(2);
		assertThat(stats.limited("ip")).isEqualTo(1);
		assertThat(stats.allowed("login-ip")).isEqualTo(1);
		assertThat(stats.limited("login-ip")).isZero();
	}

	@Test
	void theSnapshotIsAnImmutableCopy() {
		InMemoryRateLimitStats stats = new InMemoryRateLimitStats();
		stats.recordAllowed("ip");

		Map<String, Counts> snapshot = stats.snapshot();
		stats.recordLimited("ip");

		assertThat(snapshot).containsEntry("ip", new Counts(1, 0));
		assertThat(stats.snapshot()).containsEntry("ip", new Counts(1, 1));
		assertThatThrownBy(() -> snapshot.put("x", new Counts(0, 0))).isInstanceOf(UnsupportedOperationException.class);
	}

	@Test
	void manyThreadsNeverLoseAnIncrement() throws Exception {
		InMemoryRateLimitStats stats = new InMemoryRateLimitStats();
		ExecutorService pool = Executors.newFixedThreadPool(16);
		for (int t = 0; t < 16; t++) {
			pool.submit(() -> {
				for (int i = 0; i < 5_000; i++) {
					stats.recordAllowed("merchant-key");
					stats.recordLimited("merchant-key");
				}
			});
		}
		pool.shutdown();
		assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();

		assertThat(stats.allowed("merchant-key")).isEqualTo(80_000);
		assertThat(stats.limited("merchant-key")).isEqualTo(80_000);
	}

	@Test
	void resetForgetsEverything() {
		InMemoryRateLimitStats stats = new InMemoryRateLimitStats();
		stats.recordAllowed("ip");

		stats.reset();

		assertThat(stats.snapshot()).isEmpty();
		assertThat(stats.allowed("ip")).isZero();
	}
}
