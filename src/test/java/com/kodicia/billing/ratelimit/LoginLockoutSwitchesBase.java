package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

/** The lockout is active only when BOTH the master switch and its own switch are on: the "off" variants share this. */
@SpringBootTest
@AutoConfigureMockMvc
abstract class LoginLockoutSwitchesBase {

	static final String PASSWORD = "correct horse battery staple";

	@Autowired
	MockMvc mvc;
	@Autowired
	JdbcTemplate jdbc;
	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	PasswordEncoder encoder;
	@Autowired
	LoginLockout lockout;

	String email;
	Long id;

	@BeforeEach
	void seed() {
		jdbc.update("delete from login_attempts");
		email = "sw-" + UUID.randomUUID() + "@kodicia.com";
		id = platformUsers.saveAndFlush(PlatformUser.create(email, encoder.encode(PASSWORD), "Sw", "Itch")).getId();
	}

	@AfterEach
	void clean() {
		jdbc.update("delete from login_attempts");
		jdbc.update("delete from platform_users where id = ?", id);
	}

	int login(String password) throws Exception {
		return mvc.perform(post("/api/v1/auth/platform/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}")).andReturn().getResponse()
				.getStatus();
	}

	@Test
	void tenWrongPasswordsNeverLockAndLeaveNoRow() throws Exception {
		assertThat(lockout.active()).isFalse();
		for (int i = 0; i < 10; i++) {
			assertThat(login("wrong-" + i)).isEqualTo(401);
		}

		assertThat(login(PASSWORD)).isEqualTo(200);
		assertThat(jdbc.queryForObject("select count(*) from login_attempts", Integer.class)).isZero();
	}
}
