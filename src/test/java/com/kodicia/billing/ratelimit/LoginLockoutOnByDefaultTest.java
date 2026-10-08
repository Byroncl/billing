package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/** The wiring: active by default when the limiter is on, and the cleanup job stays OFF in tests. */
class LoginLockoutOnByDefaultTest extends LoginLockoutContextBase {

	@Autowired
	LoginLockout lockout;
	@Autowired
	ApplicationContext context;
	@Autowired
	LockoutProperties properties;

	@Test
	void theLockoutIsActiveWhenTheLimiterIsOn() {
		assertThat(lockout.active()).isTrue();
		assertThat(properties).isEqualTo(LockoutProperties.defaults().withCleanupEnabled(false));
	}

	@Test
	void theCleanupSchedulerIsNotCreatedInTests() {
		assertThat(List.of(context.getBeanNamesForType(LoginAttemptCleanupScheduler.class))).isEmpty();
	}
}
