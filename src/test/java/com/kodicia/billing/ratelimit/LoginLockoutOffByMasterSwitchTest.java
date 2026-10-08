package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * {@code kodicia.ratelimit.enabled=false} (the test default, so this runs in the default context) switches the lockout off
 * even though its own switch is on (its default).
 */
class LoginLockoutOffByMasterSwitchTest extends LoginLockoutSwitchesBase {

	@Test
	void theOwnSwitchIsOnYetTheLockoutIsInactive() {
		assertThat(lockout.active()).isFalse();
	}
}
