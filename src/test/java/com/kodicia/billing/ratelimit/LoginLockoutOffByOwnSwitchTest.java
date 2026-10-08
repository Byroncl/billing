package com.kodicia.billing.ratelimit;

import org.springframework.test.context.TestPropertySource;

/** The limiter is on but {@code kodicia.ratelimit.lockout.enabled=false}: no lockout. */
@TestPropertySource(properties = { "kodicia.ratelimit.enabled=true", "kodicia.ratelimit.sweep-enabled=false",
		"kodicia.ratelimit.login-ip.per-minute=100000", "kodicia.ratelimit.login-ip.burst=100000",
		"kodicia.ratelimit.ip.per-minute=100000", "kodicia.ratelimit.lockout.enabled=false" })
class LoginLockoutOffByOwnSwitchTest extends LoginLockoutSwitchesBase {
}
