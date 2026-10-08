package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * The per-IP login bucket answers 429 BEFORE the lockout is even consulted; the two counters are independent. Runs in
 * the context of {@link RateLimitIntegrationTestBase} (login-ip burst 3, one token per second, hand-driven clock), which
 * also has the lockout active because the limiter is on.
 */
class LoginLockoutBucketTest extends RateLimitIntegrationTestBase {

	@Autowired
	JdbcTemplate jdbc;
	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	PasswordEncoder encoder;

	String email;
	Long id;

	@BeforeEach
	void seed() {
		jdbc.update("delete from login_attempts");
		email = "bk-" + UUID.randomUUID() + "@kodicia.com";
		id = platformUsers.saveAndFlush(PlatformUser.create(email, encoder.encode("pw-correct-horse"), "Bu", "Cket")).getId();
	}

	@AfterEach
	void clean() {
		jdbc.update("delete from login_attempts");
		jdbc.update("delete from platform_users where id = ?", id);
	}

	private int login(String password) throws Exception {
		return mvc.perform(from(post("/api/v1/auth/platform/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"), ADDRESS)).andReturn()
				.getResponse().getStatus();
	}

	@Test
	void aRequestTheBucketRejectsIsNeverCountedAsAFailureAndNeverReachesTheLockout() throws Exception {
		for (int i = 0; i < 3; i++) {
			assertThat(login("wrong-" + i)).isEqualTo(401);
		}

		assertThat(login("wrong-3")).as("the bucket answers first").isEqualTo(429);
		assertThat(login("pw-correct-horse")).isEqualTo(429);

		assertThat(jdbc.queryForObject("select failures from login_attempts", Integer.class)).isEqualTo(3);
		assertThat(jdbc.queryForObject("select count(*) from login_attempts where locked_until is not null",
				Integer.class)).isZero();
	}

	@Test
	void theBucketRefillsIndependentlyOfTheLockout() throws Exception {
		for (int i = 0; i < 4; i++) {
			login("wrong-" + i);
		}
		clock.advance(Duration.ofSeconds(3));

		assertThat(login("wrong-4")).as("tokens again: the 4th failure, a normal 401").isEqualTo(401);
		assertThat(login("wrong-5")).as("the 5th failure locks, still a normal 401").isEqualTo(401);
		clock.advance(Duration.ofSeconds(2));
		assertThat(login("pw-correct-horse")).as("a token, but the pair is locked now").isEqualTo(401);
	}
}
