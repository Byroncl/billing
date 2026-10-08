package com.kodicia.billing.ratelimit;

import com.kodicia.billing.outbox.MutableClock;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;

/**
 * ONE Spring context for every lockout test that needs the limiter ON with a hand-driven clock (HTTP flows, concurrency,
 * clean-up, wiring). The suite keeps a bounded cache of contexts and evicting an old one closes its database sessions,
 * which makes an unrelated H2 CHECK constraint fail later, so these tests deliberately share a single configuration.
 *
 * <p>The limiter is on with limits too high to interfere (the per-IP login bucket has its own test), the lock wait is
 * 1.5 s, and a recording password encoder counts BCrypt verifications (the "no BCrypt skipped" proof).
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = { "kodicia.ratelimit.enabled=true", "kodicia.ratelimit.sweep-enabled=false",
		"kodicia.ratelimit.lockout.cleanup-enabled=false", "kodicia.ratelimit.ip.per-minute=100000",
		"kodicia.ratelimit.login-ip.per-minute=100000", "kodicia.ratelimit.login-ip.burst=100000",
		"kodicia.limits.lock-timeout-ms=1500" })
@Import(LoginLockoutContextBase.Config.class)
public abstract class LoginLockoutContextBase {

	/** Counts {@code matches} calls (one per credential verification) and delegates to a cheap BCrypt. */
	public static final class CountingPasswordEncoder implements PasswordEncoder {

		private final PasswordEncoder delegate = new BCryptPasswordEncoder(4);
		private final AtomicInteger verifications = new AtomicInteger();

		@Override
		public String encode(CharSequence rawPassword) {
			return delegate.encode(rawPassword);
		}

		@Override
		public boolean matches(CharSequence rawPassword, String encodedPassword) {
			verifications.incrementAndGet();
			return delegate.matches(rawPassword, encodedPassword);
		}

		public int verifications() {
			return verifications.get();
		}

		public void reset() {
			verifications.set(0);
		}
	}

	@TestConfiguration
	static class Config {

		@Bean
		@Primary
		MutableClock lockoutTestClock() {
			return new MutableClock(Instant.parse("2026-10-08T10:00:00Z"));
		}

		@Bean
		@Primary
		CountingPasswordEncoder countingPasswordEncoder() {
			return new CountingPasswordEncoder();
		}
	}
}
