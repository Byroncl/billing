package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.observability.RedisRateLimitMeters;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Which limiter the filters get: memory by default, Redis (with the in-memory one as fallback) when configured. */
class RateLimitStoreConfigTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withUserConfiguration(RateLimitConfig.class).withPropertyValues("kodicia.ratelimit.sweep-interval-ms=600000");

	@Test
	void byDefaultTheOnlyLimiterIsTheInMemoryOne() {
		runner.run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).hasSingleBean(RateLimiter.class).hasSingleBean(RateLimiterRegistry.class)
					.doesNotHaveBean(RedisRateLimiter.class).doesNotHaveBean(LettuceScriptExecutor.class);
			assertThat(context.getBean(RateLimiter.class)).isSameAs(context.getBean(RateLimiterRegistry.class));
		});
	}

	@Test
	void storeMemoryIsTheSameAsTheDefault() {
		runner.withPropertyValues("kodicia.ratelimit.store=memory").run(context -> {
			assertThat(context).hasNotFailed().doesNotHaveBean(RedisRateLimiter.class);
		});
	}

	@Test
	void storeRedisMakesTheRedisLimiterThePrimaryOneAndKeepsTheRegistryAsFallbackAndStartsWithoutARedis() {
		// Nothing listens on this port: the start must not depend on Redis being up.
		runner.withPropertyValues("kodicia.ratelimit.store=redis", "kodicia.ratelimit.redis.url=redis://127.0.0.1:1",
				"kodicia.ratelimit.redis.password=not-printed").run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).hasSingleBean(RedisRateLimiter.class).hasSingleBean(RateLimiterRegistry.class);
					assertThat(context.getBean(RateLimiter.class)).isInstanceOf(RedisRateLimiter.class);
					assertThat(context.getBean(RateLimitSweeper.class)).isNotNull();
				});
	}

	@Test
	void withRedisDownARequestIsStillDecidedLocallyAndTheMetricsShowTheDegradation() {
		runner.withPropertyValues("kodicia.ratelimit.store=redis", "kodicia.ratelimit.redis.url=redis://127.0.0.1:1",
				"kodicia.ratelimit.redis.connect-timeout=200ms").run(context -> {
					RateLimiter limiter = context.getBean(RateLimiter.class);
					RedisRateLimiter redis = context.getBean(RedisRateLimiter.class);
					RateLimiterRegistry.Probe probe = new RateLimiterRegistry.Probe("ip", "hash", 60, 1);

					assertThat(limiter.acquire(List.of(probe), List.of()).allowed()).isTrue();
					assertThat(limiter.acquire(List.of(probe), List.of()).allowed()).isFalse();

					assertThat(redis.errors()).isEqualTo(1);
					assertThat(redis.isDegraded()).isTrue();
					SimpleMeterRegistry meters = new SimpleMeterRegistry();
					new RedisRateLimitMeters(context.getBeanProvider(RedisRateLimiter.class)).bindTo(meters);
					assertThat(meters.get(RedisRateLimitMeters.ERRORS).functionCounter().count()).isEqualTo(1);
					assertThat(meters.get(RedisRateLimitMeters.DEGRADED).gauge().value()).isEqualTo(1);
					assertThat(meters.get(RedisRateLimitMeters.FALLBACKS).tag("policy", "local").functionCounter().count())
							.isEqualTo(2);
				});
	}

	@Test
	void noRedisMetricsExistInMemoryMode() {
		runner.run(context -> {
			SimpleMeterRegistry meters = new SimpleMeterRegistry();
			new RedisRateLimitMeters(context.getBeanProvider(RedisRateLimiter.class)).bindTo(meters);
			assertThat(meters.getMeters()).isEmpty();
		});
	}

	@Test
	void aMisspeltStoreStopsTheStartup() {
		runner.withPropertyValues("kodicia.ratelimit.store=redsi").run(context -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure()).hasRootCauseMessage("kodicia.ratelimit.store must be 'memory' or 'redis'");
		});
	}

	@Test
	void whenTheLimiterIsDisabledNoStoreIsCreatedEvenIfRedisIsSelected() {
		runner.withPropertyValues("kodicia.ratelimit.enabled=false", "kodicia.ratelimit.store=redis").run(context -> {
			assertThat(context).hasNotFailed().doesNotHaveBean(RedisRateLimiter.class)
					.doesNotHaveBean(LettuceScriptExecutor.class);
		});
	}
}
