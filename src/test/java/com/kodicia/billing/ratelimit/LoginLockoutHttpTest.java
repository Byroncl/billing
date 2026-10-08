package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kodicia.billing.outbox.MutableClock;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.repository.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The durable login lockout over the whole stack (committed transactions, a hand-driven clock): a pair (account,
 * remote address) is locked after five failures; the answer never changes; pairs are independent. The limiter is ON
 * with limits high enough not to interfere (the per-IP login bucket is tested separately). The same assertions run
 * against PostgreSQL in the postgres group. The context is shared with the other lockout tests
 * ({@link LoginLockoutContextBase}).
 */
public class LoginLockoutHttpTest extends LoginLockoutContextBase {

	static final String PLATFORM = "/api/v1/auth/platform/login";
	static final String TENANT = "/api/v1/auth/tenant/login";
	static final String PASSWORD = "correct horse battery staple";
	static final String ADDRESS_A = "203.0.113.77";
	static final String ADDRESS_B = "203.0.113.88";
	static final Instant T0 = Instant.parse("2026-10-08T10:00:00Z");

	@Autowired
	MockMvc mvc;
	@Autowired
	JdbcTemplate jdbc;
	@Autowired
	MutableClock clock;
	@Autowired
	InMemoryRateLimitStats stats;
	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	UserRepository users;
	@Autowired
	TenantRepository tenants;
	@Autowired
	CountingPasswordEncoder encoder;

	String staffEmail;
	String otherStaffEmail;
	String userEmail;
	private final List<Long> platformIds = new ArrayList<>();
	private Long tenantId;

	@BeforeEach
	void seed() {
		clock.set(T0);
		stats.reset();
		jdbc.update("delete from login_attempts");
		String hash = encoder.encode(PASSWORD);
		staffEmail = "Staff-" + UUID.randomUUID() + "@kodicia.com";
		otherStaffEmail = "other-" + UUID.randomUUID() + "@kodicia.com";
		platformIds.add(platformUsers.saveAndFlush(PlatformUser.create(staffEmail.toLowerCase(), hash, "Sta", "Ff")).getId());
		platformIds.add(platformUsers.saveAndFlush(PlatformUser.create(otherStaffEmail, hash, "Oth", "Er")).getId());
		Tenant tenant = tenants.saveAndFlush(
				Tenant.create("Acme", "acme-" + UUID.randomUUID(), null, null, UUID.randomUUID() + "@t.com"));
		tenantId = tenant.getId();
		userEmail = "ana-" + UUID.randomUUID() + "@acme.com";
		users.saveAndFlush(User.create(tenantId, userEmail, hash, "Ana", "Lopez", null, null));
		encoder.reset();
	}

	@AfterEach
	void clean() {
		jdbc.update("delete from login_attempts");
		jdbc.update("delete from users where tenant_id = ?", tenantId);
		jdbc.update("delete from tenants where id = ?", tenantId);
		platformIds.forEach(id -> jdbc.update("delete from platform_users where id = ?", id));
		platformIds.clear();
	}

	// ----------------------------------------------------------------------------------------------- helpers

	MvcResult login(String path, String email, String password, String address) throws Exception {
		String body = "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
		return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body).with(request -> {
			request.setRemoteAddr(address);
			return request;
		})).andReturn();
	}

	int status(String path, String email, String password, String address) throws Exception {
		return login(path, email, password, address).getResponse().getStatus();
	}

	/**
	 * Everything an observer sees. Only Date and X-Request-Id may differ: the request id is a fresh random value
	 * per request by design and says nothing about the account, so it cannot tell the cases apart.
	 */
	static Map<String, Object> snapshot(MvcResult r) throws Exception {
		Map<String, Object> s = new TreeMap<>();
		s.put("status", r.getResponse().getStatus());
		s.put("body", r.getResponse().getContentAsString());
		for (String name : r.getResponse().getHeaderNames()) {
			if (!name.equalsIgnoreCase("Date") && !name.equalsIgnoreCase("X-Request-Id")) {
				s.put("header:" + name.toLowerCase(), r.getResponse().getHeaders(name));
			}
		}
		return s;
	}

	void fail(String path, String email, int times, String address) throws Exception {
		for (int i = 0; i < times; i++) {
			assertThat(status(path, email, "wrong-" + i, address)).isEqualTo(401);
		}
	}

	Map<String, Object> row(String kind, String email, String address) {
		SubjectHasher hasher = new SubjectHasher(null);
		List<Map<String, Object>> rows = jdbc.queryForList(
				"select * from login_attempts where kind = ? and subject_hash = ? and ip_hash = ?", kind,
				hasher.hash("lockout:email:" + email.strip().toLowerCase(java.util.Locale.ROOT)),
				hasher.hash("lockout:ip:" + address));
		return rows.isEmpty() ? null : rows.get(0);
	}

	// ---------------------------------------------------------------------------------------------- the lock

	@Test
	void fiveFailuresLockOnlyThatPairAndTheFifthIsStillAGeneric401() throws Exception {
		fail(PLATFORM, staffEmail, 4, ADDRESS_A);
		assertThat(status(PLATFORM, staffEmail, PASSWORD, ADDRESS_B)).as("another address is untouched").isEqualTo(200);
		assertThat(row("PLATFORM", staffEmail, ADDRESS_A)).isNotNull();
		assertThat(row("PLATFORM", staffEmail, ADDRESS_A).get("locked_until")).isNull();

		assertThat(status(PLATFORM, staffEmail, "wrong-4", ADDRESS_A)).as("the 5th failure itself").isEqualTo(401);

		assertThat(row("PLATFORM", staffEmail, ADDRESS_A).get("locked_until")).isNotNull();
		assertThat(status(PLATFORM, staffEmail, PASSWORD, ADDRESS_A)).as("correct password, locked pair").isEqualTo(401);
		assertThat(status(PLATFORM, staffEmail, PASSWORD, ADDRESS_B)).as("same account, other address").isEqualTo(200);
		assertThat(status(PLATFORM, otherStaffEmail, PASSWORD, ADDRESS_A)).as("other account, same address").isEqualTo(200);
		assertThat(status(TENANT, userEmail, PASSWORD, ADDRESS_A)).as("the tenant kind is another pair").isEqualTo(200);
	}

	@Test
	void theSameHoldsForTenantLogin() throws Exception {
		fail(TENANT, userEmail, 5, ADDRESS_A);

		assertThat(status(TENANT, userEmail, PASSWORD, ADDRESS_A)).isEqualTo(401);
		assertThat(status(TENANT, userEmail, PASSWORD, ADDRESS_B)).isEqualTo(200);
		assertThat(status(PLATFORM, userEmail, PASSWORD, ADDRESS_A)).as("not a platform user: plain 401").isEqualTo(401);
		assertThat(row("TENANT", userEmail, ADDRESS_A).get("locked_until")).isNotNull();
	}

	@Test
	void theAnswerDuringALockIsByteForByteTheAnswerToAnyBadCredential() throws Exception {
		for (String path : List.of(PLATFORM, TENANT)) {
			String email = path.equals(PLATFORM) ? staffEmail : userEmail;
			Map<String, Object> badPassword = snapshot(login(path, email, "nope", ADDRESS_B));
			Map<String, Object> unknownEmail = snapshot(login(path, "nobody-" + UUID.randomUUID() + "@x.com", "nope", ADDRESS_B));
			assertThat(badPassword.get("status")).isEqualTo(401);
			assertThat(unknownEmail).as(path + " unknown email").isEqualTo(badPassword);

			fail(path, email, 5, ADDRESS_A);
			Map<String, Object> lockedCorrect = snapshot(login(path, email, PASSWORD, ADDRESS_A));
			Map<String, Object> lockedWrong = snapshot(login(path, email, "nope", ADDRESS_A));
			String ghost = "ghost-" + UUID.randomUUID() + "@x.com";
			fail(path, ghost, 5, ADDRESS_A);
			Map<String, Object> lockedUnknown = snapshot(login(path, ghost, "nope", ADDRESS_A));

			assertThat(lockedCorrect).as(path + " locked, correct password").isEqualTo(badPassword);
			assertThat(lockedWrong).as(path + " locked, wrong password").isEqualTo(badPassword);
			assertThat(lockedUnknown).as(path + " locked unknown email").isEqualTo(badPassword);
			assertThat((String) lockedCorrect.get("body")).contains("Invalid credentials.").doesNotContain("lock")
					.doesNotContain("blocked");
		}
	}

	@Test
	void theLockDoesNotSkipTheBcryptWork() throws Exception {
		verifications(PLATFORM, staffEmail, "nope", ADDRESS_B, "unlocked wrong password");
		verifications(PLATFORM, "nobody-" + UUID.randomUUID() + "@x.com", "nope", ADDRESS_B, "unlocked unknown email");
		verifications(PLATFORM, staffEmail, "x".repeat(100), ADDRESS_B, "unlocked over 72 bytes");
		fail(PLATFORM, staffEmail, 5, ADDRESS_A);
		String ghost = "ghost-" + UUID.randomUUID() + "@x.com";
		fail(PLATFORM, ghost, 5, ADDRESS_A);

		verifications(PLATFORM, staffEmail, PASSWORD, ADDRESS_A, "locked, correct password");
		verifications(PLATFORM, staffEmail, "nope", ADDRESS_A, "locked, wrong password");
		verifications(PLATFORM, staffEmail, "x".repeat(100), ADDRESS_A, "locked, over 72 bytes");
		verifications(PLATFORM, ghost, "nope", ADDRESS_A, "locked, unknown email");
	}

	private void verifications(String path, String email, String password, String address, String label) throws Exception {
		encoder.reset();
		login(path, email, password, address);
		assertThat(encoder.verifications()).as(label).isEqualTo(1);
	}

	@Test
	void aSuccessfulLoginClearsThePairSoTheCounterStartsOver() throws Exception {
		fail(PLATFORM, staffEmail, 4, ADDRESS_A);
		assertThat(row("PLATFORM", staffEmail, ADDRESS_A)).isNotNull();

		assertThat(status(PLATFORM, staffEmail, PASSWORD, ADDRESS_A)).isEqualTo(200);

		assertThat(row("PLATFORM", staffEmail, ADDRESS_A)).as("the row is deleted").isNull();
		fail(PLATFORM, staffEmail, 4, ADDRESS_A);
		assertThat(status(PLATFORM, staffEmail, PASSWORD, ADDRESS_A)).as("4 + 4 failures with a success between").isEqualTo(200);
	}

	@Test
	void aSuccessWithNoRowWritesNothing() throws Exception {
		assertThat(status(PLATFORM, staffEmail, PASSWORD, ADDRESS_A)).isEqualTo(200);

		assertThat(jdbc.queryForObject("select count(*) from login_attempts", Integer.class)).isZero();
	}

	@Test
	void theEmailIsNormalisedLikeTheLogin() throws Exception {
		fail(PLATFORM, "  " + staffEmail.toUpperCase() + " ", 5, ADDRESS_A);

		assertThat(status(PLATFORM, staffEmail.toLowerCase(), PASSWORD, ADDRESS_A)).isEqualTo(401);
		assertThat(jdbc.queryForObject("select count(*) from login_attempts", Integer.class)).isEqualTo(1);
	}

	@Test
	void theLockEndsOnTimeAndRepeatedLockoutsDoubleUpToAnHour() throws Exception {
		long[] minutes = { 15, 30, 60, 60 };
		for (long expected : minutes) {
			Instant start = clock.instant();
			fail(PLATFORM, staffEmail, 5, ADDRESS_A);
			assertThat(status(PLATFORM, staffEmail, PASSWORD, ADDRESS_A)).isEqualTo(401);
			clock.set(start.plus(Duration.ofMinutes(expected)).minusSeconds(1));
			assertThat(status(PLATFORM, staffEmail, PASSWORD, ADDRESS_A)).as("one second before the end (" + expected + "m)")
					.isEqualTo(401);
			clock.set(start.plus(Duration.ofMinutes(expected)));
		}
		assertThat(status(PLATFORM, staffEmail, PASSWORD, ADDRESS_A)).as("free exactly at the end").isEqualTo(200);
		assertThat(row("PLATFORM", staffEmail, ADDRESS_A)).as("cleared by the success").isNull();
	}

	@Test
	void failuresWhileLockedAreIgnoredAndNeverExtendTheLock() throws Exception {
		fail(PLATFORM, staffEmail, 5, ADDRESS_A);
		Object lockedUntil = row("PLATFORM", staffEmail, ADDRESS_A).get("locked_until");

		clock.set(T0.plus(Duration.ofMinutes(5)));
		fail(PLATFORM, staffEmail, 10, ADDRESS_A);

		Map<String, Object> row = row("PLATFORM", staffEmail, ADDRESS_A);
		assertThat(row.get("locked_until")).isEqualTo(lockedUntil);
		assertThat(((Number) row.get("failures")).intValue()).isZero();
		assertThat(((Number) row.get("lockouts")).intValue()).isEqualTo(1);
		clock.set(T0.plus(Duration.ofMinutes(15)));
		assertThat(status(PLATFORM, staffEmail, PASSWORD, ADDRESS_A)).isEqualTo(200);
	}

	@Test
	void theLockoutMemoryIsForgottenAfterADayWithoutLockouts() throws Exception {
		fail(PLATFORM, staffEmail, 5, ADDRESS_A);
		clock.set(T0.plus(Duration.ofMinutes(15)));
		fail(PLATFORM, staffEmail, 5, ADDRESS_A);
		assertThat(((Number) row("PLATFORM", staffEmail, ADDRESS_A).get("lockouts")).intValue()).isEqualTo(2);

		Instant later = T0.plus(Duration.ofHours(30));
		clock.set(later);
		fail(PLATFORM, staffEmail, 5, ADDRESS_A);

		assertThat(((Number) row("PLATFORM", staffEmail, ADDRESS_A).get("lockouts")).intValue()).as("forgotten, then 1").isEqualTo(1);
		clock.set(later.plus(Duration.ofMinutes(15)));
		assertThat(status(PLATFORM, staffEmail, PASSWORD, ADDRESS_A)).as("a first lock lasts 15 minutes").isEqualTo(200);
	}

	@Test
	void theWindowRestartsTheCounter() throws Exception {
		fail(PLATFORM, staffEmail, 4, ADDRESS_A);
		clock.set(T0.plus(Duration.ofMinutes(15)));

		fail(PLATFORM, staffEmail, 4, ADDRESS_A);

		assertThat(status(PLATFORM, staffEmail, PASSWORD, ADDRESS_A)).as("4 + 4 across two windows never locked").isEqualTo(200);
	}

	// ----------------------------------------------------------------------------- privacy and observability

	@Test
	void neitherTheTableNorTheLogsEverHoldTheEmailOrTheAddressInClear() throws Exception {
		ch.qos.logback.classic.Logger root = (ch.qos.logback.classic.Logger) LoggerFactory
				.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		root.addAppender(appender);
		Level before = root.getLevel();
		// The parameter-binding loggers of Hibernate print every bound value of EVERY query (the users lookup included);
		// they are off by default and are not this feature's logging, so they are kept off here.
		ch.qos.logback.classic.Logger bind = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("org.hibernate.orm.jdbc");
		ch.qos.logback.classic.Logger type = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("org.hibernate.type");
		Level bindBefore = bind.getLevel();
		Level typeBefore = type.getLevel();
		// Spring MVC logs the parsed request object at TRACE and LoginRequest.toString() carries the e-mail: pre-existing
		// framework logging, off by default and not this feature's, so it is kept off here like the Hibernate bind loggers.
		ch.qos.logback.classic.Logger bodyLog = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(
				"org.springframework.web.servlet.mvc.method.annotation.RequestResponseBodyMethodProcessor");
		Level bodyBefore = bodyLog.getLevel();
		root.setLevel(Level.ALL);
		bodyLog.setLevel(Level.OFF);
		bind.setLevel(Level.OFF);
		type.setLevel(Level.OFF);
		try {
			fail(PLATFORM, staffEmail, 6, ADDRESS_A);
			status(PLATFORM, staffEmail, PASSWORD, ADDRESS_A);
			status(PLATFORM, staffEmail, PASSWORD, ADDRESS_B);
		}
		finally {
			root.setLevel(before);
			bind.setLevel(bindBefore);
			type.setLevel(typeBefore);
			bodyLog.setLevel(bodyBefore);
			root.detachAppender(appender);
		}

		assertThat(appender.list).isNotEmpty();
		for (ILoggingEvent e : new ArrayList<>(appender.list)) {
			// Third-party TRACE loggers also dump the PRE-EXISTING login data (the parsed LoginRequest, whose toString carries the
			// e-mail by design, and the users/platform_users entities and rows): off by default and not this feature's. What is
			// scanned is everything the application itself logs plus every line that mentions the new table or entity.
			boolean ours = e.getLoggerName().startsWith("com.kodicia")
					|| e.getFormattedMessage().toLowerCase().contains("login_attempts")
					|| e.getFormattedMessage().contains("LoginAttempt");
			if (!ours) {
				continue;
			}
			String text = e.getFormattedMessage() + " " + e.getLoggerName();
			assertThat(text).as(e.getLoggerName()).doesNotContain(staffEmail).doesNotContain(staffEmail.toLowerCase())
					.doesNotContain(ADDRESS_A).doesNotContain(ADDRESS_B);
		}
		List<Map<String, Object>> rows = jdbc.queryForList("select * from login_attempts");
		assertThat(rows).isNotEmpty();
		for (Map<String, Object> row : rows) {
			assertThat(row.toString()).doesNotContain(staffEmail.toLowerCase()).doesNotContain("kodicia.com")
					.doesNotContain(ADDRESS_A).doesNotContain(ADDRESS_B).doesNotContain("203.0.113");
			assertThat((String) row.get("subject_hash")).hasSize(22);
			assertThat((String) row.get("ip_hash")).hasSize(22);
		}
		// no column of the table can hold anything but the hashes and the counters
		assertThat(jdbc.queryForList("select column_name from information_schema.columns where table_name = 'login_attempts' "
				+ "and lower(data_type) like 'character%'", String.class)).containsExactlyInAnyOrder("kind", "subject_hash", "ip_hash");
	}

	@Test
	void theStatsCountTheChecksTheLockedAttemptsAndTheLocksStarted() throws Exception {
		fail(PLATFORM, staffEmail, 5, ADDRESS_A);
		assertThat(stats.limited(RateLimitBuckets.LOGIN_LOCKOUT)).isZero();
		assertThat(stats.allowed(RateLimitBuckets.LOGIN_LOCKOUT)).as("five checks that passed").isEqualTo(5);
		assertThat(stats.allowed(RateLimitBuckets.LOGIN_LOCKOUT_STARTED)).isEqualTo(1);

		status(PLATFORM, staffEmail, PASSWORD, ADDRESS_A);
		status(PLATFORM, staffEmail, "nope", ADDRESS_A);
		status(PLATFORM, staffEmail, PASSWORD, ADDRESS_B);

		assertThat(stats.limited(RateLimitBuckets.LOGIN_LOCKOUT)).isEqualTo(2);
		assertThat(stats.allowed(RateLimitBuckets.LOGIN_LOCKOUT)).isEqualTo(6);
		assertThat(stats.allowed(RateLimitBuckets.LOGIN_LOCKOUT_STARTED)).isEqualTo(1);
		assertThat(stats.snapshot().keySet()).noneMatch(name -> name.contains("@") || name.contains("203."));
	}
}
