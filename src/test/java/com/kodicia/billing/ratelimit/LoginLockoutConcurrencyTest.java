package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.kodicia.billing.outbox.MutableClock;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The lockout under real threads and real commits (H2 here, PostgreSQL in the postgres group): the race-safe lazy
 * creation of the pair row, exactly one lock however many failures arrive at once, independent pairs that never wait for
 * each other, and the bounded wait on a held row (lock timeout 1.5 s).
 */
public class LoginLockoutConcurrencyTest extends LoginLockoutContextBase {

	static final Instant T0 = Instant.parse("2026-10-08T10:00:00Z");
	static final String IP = "203.0.113.50";

	@Autowired
	LoginLockout lockout;
	@Autowired
	LoginAttemptRepository repository;
	@Autowired
	JdbcTemplate jdbc;
	@Autowired
	PlatformTransactionManager transactionManager;
	@Autowired
	InMemoryRateLimitStats stats;
	@Autowired
	MutableClock clock;
	@Autowired
	MockMvc mvc;
	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	CountingPasswordEncoder encoder;

	private final List<Long> platformIds = new ArrayList<>();

	@BeforeEach
	void reset() {
		clock.set(T0);
		stats.reset();
		jdbc.update("delete from login_attempts");
	}

	@AfterEach
	void clean() {
		jdbc.update("delete from login_attempts");
		platformIds.forEach(id -> jdbc.update("delete from platform_users where id = ?", id));
		platformIds.clear();
	}

	/** Runs {@code task} on {@code threads} threads released at the same instant; rethrows the first failure. */
	private void atOnce(int threads, java.util.function.IntConsumer task) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch go = new CountDownLatch(1);
		try {
			List<Future<?>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				int n = i;
				futures.add(pool.submit(() -> {
					ready.countDown();
					go.await();
					task.accept(n);
					return null;
				}));
			}
			assertThat(ready.await(30, TimeUnit.SECONDS)).isTrue();
			go.countDown();
			for (Future<?> f : futures) {
				f.get(60, TimeUnit.SECONDS);
			}
		}
		finally {
			pool.shutdownNow();
		}
	}

	private Map<String, Object> onlyRow() {
		List<Map<String, Object>> rows = jdbc.queryForList("select * from login_attempts");
		assertThat(rows).as("exactly one pair row").hasSize(1);
		return rows.get(0);
	}

	@Test
	void sixteenThreadsFailingForOnePairCreateOneRowAndExactlyOneLock() throws Exception {
		String email = "race-" + UUID.randomUUID() + "@kodicia.com";

		atOnce(16, n -> lockout.recordFailure("PLATFORM", email, IP));

		Map<String, Object> row = onlyRow();
		assertThat(((Number) row.get("lockouts")).intValue()).as("one lock, not several").isEqualTo(1);
		assertThat(((Number) row.get("failures")).intValue()).as("the counter restarted at the lock and the "
				+ "late failures were ignored").isZero();
		assertThat(((Number) row.get("version")).longValue()).as("5 recorded failures (+ the insert), none lost").isEqualTo(5);
		assertThat(row.get("locked_until")).isNotNull();
		assertThat(stats.allowed(RateLimitBuckets.LOGIN_LOCKOUT_STARTED)).isEqualTo(1);
		assertThat(lockout.check("PLATFORM", email, IP)).isEqualTo(LoginLockout.Status.LOCKED);
	}

	@Test
	void fourConcurrentFailuresAreCountedExactlyAndNeverLock() throws Exception {
		String email = "four-" + UUID.randomUUID() + "@kodicia.com";

		atOnce(4, n -> lockout.recordFailure("PLATFORM", email, IP));

		Map<String, Object> row = onlyRow();
		assertThat(((Number) row.get("failures")).intValue()).isEqualTo(4);
		assertThat(row.get("locked_until")).isNull();
		assertThat(((Number) row.get("lockouts")).intValue()).isZero();
	}

	@Test
	void firstFailuresOfManyDifferentPairsAtOnceEachCreateTheirOwnRow() throws Exception {
		atOnce(16, n -> lockout.recordFailure("PLATFORM", "many-" + n + "@kodicia.com", IP));

		assertThat(jdbc.queryForObject("select count(*) from login_attempts", Integer.class)).isEqualTo(16);
		assertThat(jdbc.queryForObject("select count(*) from login_attempts where failures = 1", Integer.class))
				.isEqualTo(16);
	}

	@Test
	void concurrentSuccessAndFailureNeverLeaveABrokenRow() throws Exception {
		String email = "mix-" + UUID.randomUUID() + "@kodicia.com";
		lockout.recordFailure("PLATFORM", email, IP);

		atOnce(6, n -> {
			if (n % 2 == 0) {
				lockout.recordFailure("PLATFORM", email, IP);
			}
			else {
				lockout.clear("PLATFORM", email, IP);
			}
		});

		int rows = jdbc.queryForObject("select count(*) from login_attempts", Integer.class);
		assertThat(rows).isLessThanOrEqualTo(1);
		if (rows == 1) {
			assertThat(((Number) onlyRow().get("failures")).intValue()).isBetween(1, 4);
		}
	}

	/** Holds the row lock of a pair in an open transaction on another thread until released. */
	private final class Held implements AutoCloseable {

		private final CountDownLatch locked = new CountDownLatch(1);
		private final CountDownLatch release = new CountDownLatch(1);
		private final ExecutorService pool = Executors.newSingleThreadExecutor();
		private final Future<?> task;

		Held(String email, String ip) throws Exception {
			String subject = new SubjectHasher(null).hash("lockout:email:" + email);
			String ipHash = new SubjectHasher(null).hash("lockout:ip:" + ip);
			task = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
				repository.lock("PLATFORM", subject, ipHash, 5000);
				locked.countDown();
				try {
					release.await(60, TimeUnit.SECONDS);
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}));
			assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
		}

		@Override
		public void close() throws Exception {
			release.countDown();
			task.get(30, TimeUnit.SECONDS);
			pool.shutdown();
		}
	}

	@Test
	void aHeldPairNeverBlocksAnotherPairNorTheUnlockedRead() throws Exception {
		String held = "held-" + UUID.randomUUID() + "@kodicia.com";
		String free = "free-" + UUID.randomUUID() + "@kodicia.com";
		lockout.recordFailure("PLATFORM", held, IP);

		try (Held h = new Held(held, IP)) {
			long started = System.nanoTime();
			lockout.recordFailure("PLATFORM", free, IP);
			lockout.recordFailure("PLATFORM", held, "203.0.113.51");
			assertThat(lockout.check("PLATFORM", held, IP)).as("a plain read never waits for a row lock")
					.isEqualTo(LoginLockout.Status.TRACKED);
			long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

			assertThat(elapsedMs).as("no waiting for the held row").isLessThan(1000);
		}
		assertThat(jdbc.queryForObject("select count(*) from login_attempts", Integer.class)).isEqualTo(3);
	}

	@Test
	void aTimeoutOnTheHeldPairRowAnswers503WithinTheBoundedWaitAndNothingIsRecorded() throws Exception {
		String email = "busy-" + UUID.randomUUID() + "@kodicia.com";
		platformIds.add(platformUsers.saveAndFlush(PlatformUser.create(email, encoder.encode("pw-correct-horse"), "Bu", "Sy"))
				.getId());
		lockout.recordFailure("PLATFORM", email, "127.0.0.1");

		try (Held h = new Held(email, "127.0.0.1")) {
			long started = System.nanoTime();
			int wrong = status(email, "wrong");
			int correct = status(email, "pw-correct-horse");
			long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

			assertThat(wrong).as("a failure that cannot take the row in time").isEqualTo(503);
			assertThat(correct).as("a success that cannot clear the pair in time: no token").isEqualTo(503);
			assertThat(elapsedMs).as("bounded: 2 x 1.5 s + work").isLessThan(12_000);
		}
		assertThat(((Number) onlyRow().get("failures")).intValue()).as("nothing was recorded by the timed out failure")
				.isEqualTo(1);
		assertThat(status(email, "pw-correct-horse")).as("once the row is free, logins work again").isEqualTo(200);
	}

	private int status(String email, String password) throws Exception {
		return mvc.perform(post("/api/v1/auth/platform/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}")).andReturn().getResponse()
				.getStatus();
	}

	@Test
	void theLockEndsOnTimeEvenAfterConcurrentTraffic() throws Exception {
		String email = "end-" + UUID.randomUUID() + "@kodicia.com";
		atOnce(8, n -> lockout.recordFailure("PLATFORM", email, IP));
		assertThat(lockout.check("PLATFORM", email, IP)).isEqualTo(LoginLockout.Status.LOCKED);

		clock.set(T0.plus(Duration.ofMinutes(15)));

		assertThat(lockout.check("PLATFORM", email, IP)).isEqualTo(LoginLockout.Status.TRACKED);
	}
}
