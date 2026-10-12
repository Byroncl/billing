package com.kodicia.billing.ratelimit;

import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Rate limiting wiring: the in-memory limiter always exists (it is the default store and the fallback of the Redis one); with
 * {@code kodicia.ratelimit.store=redis} a {@link RedisRateLimiter} becomes the primary {@link RateLimiter} the filters use. The filters are registrations (not scanned components) so controller slice tests
 * are unaffected, like the authentication filters in {@code AuthFilterConfig}.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RateLimitProperties.class)
class RateLimitConfig {

	/** Before every authentication filter (platform 8, preflight 9, api key 10, checkout token 11). */
	static final int ORDER = 5;
	/** After the platform authentication filter (8), on its own number (nothing else uses it). */
	static final int ADMIN_USER_ORDER = 12;
	/**
	 * After the tenant authentication filter (14, see {@code AuthFilterConfig}) and before the tenant permission check (16): the
	 * same reason as the admin limiter, a limited caller is answered 429 before its permission costs a statement. The tenant
	 * numbers are appended after the existing chain (platform 8, 9, 10, 11, limiter 12, permission 13) because the two areas
	 * are disjoint prefixes, so no request meets both and the relative order between them is irrelevant.
	 */
	static final int TENANT_USER_ORDER = 15;

	private static final Logger log = LoggerFactory.getLogger(RateLimitConfig.class);

	@Bean
	InMemoryRateLimitStats rateLimitStats() {
		return new InMemoryRateLimitStats();
	}

	@Bean
	SubjectHasher subjectHasher(RateLimitProperties properties) {
		return new SubjectHasher(properties.pepperBytes());
	}

	@Bean
	FailOpenReporter failOpenReporter(ObjectProvider<Clock> clock) {
		return new FailOpenReporter(line -> log.warn("{}", line), clock.getIfUnique(Clock::systemUTC),
				Duration.ofMinutes(1));
	}

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnProperty(name = "kodicia.ratelimit.enabled", havingValue = "true", matchIfMissing = true)
	static class Enforcement {

		@Bean
		RateLimiterRegistry rateLimiterRegistry(RateLimitProperties properties, ObjectProvider<Clock> clock,
				InMemoryRateLimitStats stats) {
			return new RateLimiterRegistry(clock.getIfUnique(Clock::systemUTC), properties.maxBuckets(), stats);
		}

		/** Refuses a misspelt store at startup instead of silently running with per-instance limits. */
		@Bean
		RateLimitStore rateLimitStore(@Value("${kodicia.ratelimit.store:memory}") String store) {
			return RateLimitStore.parse(store);
		}

		/**
		 * The shared store. The client connects lazily, so a Redis that is down at startup does not stop the application: the
		 * limiter starts degraded (see {@link RedisRateLimiter}).
		 */
		@Configuration(proxyBeanMethods = false)
		@ConditionalOnProperty(name = "kodicia.ratelimit.store", havingValue = "redis")
		@EnableConfigurationProperties(RedisRateLimitProperties.class)
		static class RedisStore {

			@Bean
			LettuceScriptExecutor redisRateLimitExecutor(RedisRateLimitProperties properties) {
				return new LettuceScriptExecutor(properties);
			}

			@Bean
			@Primary
			RedisRateLimiter redisRateLimiter(LettuceScriptExecutor executor, RateLimiterRegistry fallback,
					InMemoryRateLimitStats stats, RedisRateLimitProperties properties, ObjectProvider<Clock> clock) {
				return new RedisRateLimiter(executor, fallback, stats, properties, clock.getIfUnique(Clock::systemUTC),
						line -> log.warn("{}", line));
			}
		}

		@Bean
		FilterRegistrationBean<RateLimitFilter> rateLimitFilter(RateLimiter registry,
				RateLimitProperties properties, SubjectHasher hasher, FailOpenReporter failOpen) {
			FilterRegistrationBean<RateLimitFilter> bean = new FilterRegistrationBean<>(
					new RateLimitFilter(registry, properties, hasher, failOpen));
			bean.setOrder(ORDER);
			return bean;
		}

		@Bean
		FilterRegistrationBean<AdminRateLimitFilter> adminRateLimitFilter(RateLimiter registry,
				RateLimitProperties properties, SubjectHasher hasher, FailOpenReporter failOpen) {
			FilterRegistrationBean<AdminRateLimitFilter> bean = new FilterRegistrationBean<>(
					new AdminRateLimitFilter(registry, properties, hasher, failOpen));
			bean.setOrder(ADMIN_USER_ORDER);
			return bean;
		}

		@Bean
		FilterRegistrationBean<TenantRateLimitFilter> tenantRateLimitFilter(RateLimiter registry,
				RateLimitProperties properties, SubjectHasher hasher, FailOpenReporter failOpen) {
			FilterRegistrationBean<TenantRateLimitFilter> bean = new FilterRegistrationBean<>(
					new TenantRateLimitFilter(registry, properties, hasher, failOpen));
			bean.setOrder(TENANT_USER_ORDER);
			return bean;
		}

		/**
		 * The sweep has its own switch (off in tests that do not exercise it), like the outbox schedulers. Component
		 * scanning also finds this nested class on its own, so it repeats the master switch instead of relying on the
		 * enclosing class.
		 */
		@Configuration(proxyBeanMethods = false)
		@EnableScheduling
		@ConditionalOnProperty(name = { "kodicia.ratelimit.enabled", "kodicia.ratelimit.sweep-enabled" },
				havingValue = "true", matchIfMissing = true)
		static class Sweeping {

			@Bean
			RateLimitSweeper rateLimitSweeper(RateLimiterRegistry registry) {
				return new RateLimitSweeper(registry, line -> log.warn("{}", line));
			}
		}
	}
}
