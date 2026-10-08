package com.kodicia.billing.ratelimit;

import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Wiring of the durable login lockout. The lockout service always exists (the login flow asks it whether it is active);
 * it is active only when {@code kodicia.ratelimit.enabled} AND {@code kodicia.ratelimit.lockout.enabled} are true.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ RateLimitProperties.class, LockoutProperties.class })
class LoginLockoutConfig {

	@Bean
	LoginLockout loginLockout(LoginAttemptRepository repository, SubjectHasher hasher, LockoutProperties policy,
			RateLimitProperties limits, ObjectProvider<Clock> clock, InMemoryRateLimitStats stats,
			PlatformTransactionManager transactionManager,
			@Value("${kodicia.limits.lock-timeout-ms:10000}") int lockTimeoutMillis) {
		return new LoginLockout(repository, hasher, policy, limits.enabled() && policy.enabled(),
				clock.getIfUnique(Clock::systemUTC), stats, lockTimeoutMillis).transactional(transactionManager);
	}

	@Bean
	LoginAttemptCleanup loginAttemptCleanup(LoginAttemptRepository repository, LockoutProperties policy,
			ObjectProvider<Clock> clock) {
		return new LoginAttemptCleanup(repository, policy, clock.getIfUnique(Clock::systemUTC));
	}

	/**
	 * The scheduled clean-up has its own switch (off in tests, which call the clean-up directly) and enables scheduling
	 * itself, so it works whether or not the outbox schedulers are enabled. Component scanning also finds this nested class
	 * on its own, so it repeats its own condition.
	 */
	@Configuration(proxyBeanMethods = false)
	@EnableScheduling
	@ConditionalOnProperty(name = "kodicia.ratelimit.lockout.cleanup-enabled", havingValue = "true", matchIfMissing = true)
	static class Cleaning {

		@Bean
		LoginAttemptCleanupScheduler loginAttemptCleanupScheduler(LoginAttemptCleanup cleanup) {
			return new LoginAttemptCleanupScheduler(cleanup);
		}
	}
}
