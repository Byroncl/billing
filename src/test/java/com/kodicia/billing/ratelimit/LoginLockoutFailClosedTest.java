package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import java.sql.SQLTransientConnectionException;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * FAIL CLOSED over HTTP: when the lockout store is down the login answers the standard 503 (never 401, and above all
 * never a token), whichever step failed. The lockout service is replaced by a mock that throws what the real one
 * rethrows; the real service's own mapping of failures is in {@link LoginLockoutFailureHandlingTest}.
 */
@SpringBootTest
@AutoConfigureMockMvc
class LoginLockoutFailClosedTest {

	static final String LEAK = "jdbc:postgresql://secret-host.internal:5432/billing?password=hunter2";
	static final String PASSWORD = "correct horse battery staple";

	@Autowired
	MockMvc mvc;
	@Autowired
	JdbcTemplate jdbc;
	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	PasswordEncoder encoder;
	@MockitoBean
	LoginLockout lockout;

	String email;
	Long id;

	@BeforeEach
	void seed() {
		email = "fc-" + UUID.randomUUID() + "@kodicia.com";
		id = platformUsers.saveAndFlush(PlatformUser.create(email, encoder.encode(PASSWORD), "Fa", "Il")).getId();
		when(lockout.active()).thenReturn(true);
	}

	@AfterEach
	void clean() {
		jdbc.update("delete from platform_users where id = ?", id);
	}

	private MvcResult login(String password) throws Exception {
		return mvc.perform(post("/api/v1/auth/platform/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}")).andReturn();
	}

	private void assertStandard503(MvcResult r) throws Exception {
		assertThat(r.getResponse().getStatus()).isEqualTo(503);
		assertThat(r.getResponse().getHeader("Retry-After")).isEqualTo("5");
		assertThat(r.getResponse().getContentType()).startsWith("application/problem+json");
		assertThat(r.getResponse().getContentAsString()).contains("The service is temporarily unavailable. Please retry.")
				.doesNotContain("hunter2").doesNotContain("secret-host").doesNotContain(email).doesNotContain("accessToken");
	}

	@Test
	void anOutageReadingThePairAnswers503EvenForTheCorrectPassword() throws Exception {
		when(lockout.check(anyString(), any(), any())).thenThrow(new CannotGetJdbcConnectionException(LEAK,
				new SQLTransientConnectionException(LEAK)));

		assertStandard503(login(PASSWORD));
		assertStandard503(login("wrong"));
	}

	@Test
	void anOutageRecordingTheFailureAnswers503NotTheGeneric401() throws Exception {
		when(lockout.check(anyString(), any(), any())).thenReturn(LoginLockout.Status.NONE);
		doThrow(new CannotGetJdbcConnectionException(LEAK, new SQLTransientConnectionException(LEAK))).when(lockout)
				.recordFailure(anyString(), any(), any());

		assertStandard503(login("wrong"));
	}

	@Test
	void anOutageClearingThePairAnswers503AndNoTokenIsIssued() throws Exception {
		when(lockout.check(anyString(), any(), any())).thenReturn(LoginLockout.Status.TRACKED);
		doThrow(new CannotGetJdbcConnectionException(LEAK, new SQLTransientConnectionException(LEAK))).when(lockout)
				.clear(anyString(), any(), any());

		assertStandard503(login(PASSWORD));
	}

	@Test
	void aLockTimeoutOnThePairRowAnswersTheExistingBusy503() throws Exception {
		when(lockout.check(anyString(), any(), any())).thenReturn(LoginLockout.Status.TRACKED);
		doThrow(new CannotAcquireLockException(LEAK)).when(lockout).recordFailure(anyString(), any(), any());

		MvcResult r = login("wrong");

		assertThat(r.getResponse().getStatus()).isEqualTo(503);
		assertThat(r.getResponse().getContentAsString()).doesNotContain("hunter2").doesNotContain("accessToken");
	}

	@Test
	void whenTheStoreIsBackLoginsWorkAgain() throws Exception {
		when(lockout.check(anyString(), any(), any())).thenThrow(new CannotGetJdbcConnectionException(LEAK,
				new SQLTransientConnectionException(LEAK)));
		assertStandard503(login(PASSWORD));

		doReturn(LoginLockout.Status.NONE).when(lockout).check(anyString(), any(), any());

		assertThat(login(PASSWORD).getResponse().getStatus()).isEqualTo(200);
		verify(lockout, never()).recordFailure(anyString(), any(), any());
	}
}
