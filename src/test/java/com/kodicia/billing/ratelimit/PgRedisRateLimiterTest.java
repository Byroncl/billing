package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.ratelimit.RateLimiterRegistry.Decision;
import com.kodicia.billing.ratelimit.RateLimiterRegistry.Probe;
import com.kodicia.billing.ratelimit.RedisRateLimitProperties.FailurePolicy;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;

/**
 * The Redis adapter against a REAL Redis (Testcontainers, group {@code postgres}): the shared contract, the proof that two
 * limiter instances draw from one counter, the key TTL, the recovery from a flushed script cache and the degradation when
 * Redis is stopped, unreachable or refuses the password.
 */
@Tag("postgres")
class PgRedisRateLimiterTest extends RateLimiterContractTest {

	private final List<LettuceScriptExecutor> executors = new ArrayList<>();
	private final List<String> warnings = new ArrayList<>();
	private final SubjectHasher hasher = new SubjectHasher(null);

	@AfterEach
	void closeExecutors() {
		executors.forEach(LettuceScriptExecutor::close);
	}

	RedisRateLimiter limiter(RedisRateLimitProperties properties) {
		LettuceScriptExecutor executor = new LettuceScriptExecutor(properties);
		executors.add(executor);
		return new RedisRateLimiter(executor, new RateLimiterRegistry(Clock.systemUTC(), 1000, new InMemoryRateLimitStats()),
				new InMemoryRateLimitStats(), properties, Clock.systemUTC(), warnings::add);
	}

	@Override
	RateLimiter limiter() {
		return limiter(RedisTestSupport.properties(RedisTestSupport.container()));
	}

	private RedisCommands<String, String> raw() {
		GenericContainer<?> c = RedisTestSupport.container();
		RedisURI uri = RedisURI.create(RedisTestSupport.url(c));
		uri.setCredentialsProvider(io.lettuce.core.RedisCredentialsProvider
				.from(() -> io.lettuce.core.RedisCredentials.just((String) null, RedisTestSupport.PASSWORD)));
		StatefulRedisConnection<String, String> connection = RedisClient.create().connect(uri);
		return connection.sync();
	}

	@Test
	void twoInstancesShareOneCounterEvenUnderConcurrency() throws Exception {
		RedisRateLimiter a = limiter(RedisTestSupport.properties(RedisTestSupport.container()));
		RedisRateLimiter b = limiter(RedisTestSupport.properties(RedisTestSupport.container()));
		Probe p = probe("merchant-key", "shared", 1, 25); // 25 at once, one more per minute
		AtomicInteger granted = new AtomicInteger();
		ExecutorService pool = Executors.newFixedThreadPool(8);
		CountDownLatch go = new CountDownLatch(1);
		List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
		for (int t = 0; t < 8; t++) {
			RateLimiter mine = t % 2 == 0 ? a : b;
			futures.add(pool.submit(() -> {
				go.await();
				for (int i = 0; i < 10; i++) {
					if (mine.acquire(List.of(p), List.of()).allowed()) {
						granted.incrementAndGet();
					}
				}
				return null;
			}));
		}
		go.countDown();
		for (var f : futures) {
			f.get(30, TimeUnit.SECONDS);
		}
		pool.shutdownNow();

		assertThat(granted.get()).isEqualTo(25); // 80 attempts from two instances, exactly the burst
		assertThat(a.errors() + b.errors()).isZero();
	}

	@Test
	void whatOneInstanceTakesTheOtherSeesAndARefundByTheOtherGivesItBack() {
		RedisRateLimiter a = limiter(RedisTestSupport.properties(RedisTestSupport.container()));
		RedisRateLimiter b = limiter(RedisTestSupport.properties(RedisTestSupport.container()));
		Probe p = probe("tenant-user", "u", 1, 2);

		assertThat(a.acquire(List.of(p), List.of()).allowed()).isTrue();
		assertThat(b.acquire(List.of(p), List.of()).allowed()).isTrue();
		assertThat(a.acquire(List.of(p), List.of()).allowed()).isFalse();
		b.refund(p);
		assertThat(a.acquire(List.of(p), List.of()).allowed()).isTrue();
	}

	@Test
	void theBucketRefillsWithTheTimeOfRedis() throws Exception {
		RedisRateLimiter limiter = limiter(RedisTestSupport.properties(RedisTestSupport.container()));
		Probe p = probe("ip", "fast", 600, 1); // one token every 100 ms

		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();
		Decision limited = limiter.acquire(List.of(p), List.of());
		assertThat(limited.allowed()).isFalse();
		assertThat(limited.retryAfterSeconds()).isEqualTo(1);

		Thread.sleep(250);

		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();
	}

	@Test
	void keysAreNamespacedHoldOnlyTheHashAndExpireOnceTheBucketIsFullAgain() throws Exception {
		RedisRateLimiter limiter = limiter(RedisTestSupport.properties(RedisTestSupport.container()));
		String subject = "203.0.113.77-" + UUID.randomUUID();
		Probe p = new Probe("merchant-key", hasher.hash(subject), 6000, 1); // refills in 10 ms
		String key = "kodicia:rl:merchant-key:" + p.subjectHash();
		RedisCommands<String, String> redis = raw();

		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();

		assertThat(redis.keys("*" + subject + "*")).isEmpty();
		assertThat(redis.hkeys(key)).containsExactlyInAnyOrder("u", "t");
		long ttl = redis.pttl(key);
		assertThat(ttl).isBetween(1L, 1100L); // time to refill (10 ms) plus one second of margin
		Thread.sleep(ttl + 200);
		assertThat(redis.exists(key)).isZero();
		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue(); // an expired bucket is a full one
	}

	@Test
	void aCheckOnlyBucketIsNeverCreatedInRedis() {
		RedisRateLimiter limiter = limiter(RedisTestSupport.properties(RedisTestSupport.container()));
		Probe charge = probe("merchant-key", "k", 60, 5);
		Probe check = probe("merchant-invalid-ip", "ip", 60, 5);

		assertThat(limiter.acquire(List.of(charge), List.of(check)).allowed()).isTrue();

		RedisCommands<String, String> redis = raw();
		assertThat(redis.exists("kodicia:rl:merchant-key:" + charge.subjectHash())).isEqualTo(1);
		assertThat(redis.exists("kodicia:rl:merchant-invalid-ip:" + check.subjectHash())).isZero();
	}

	@Test
	void theLargestAcceptedCapacityDoesNotLoseOrInventTokens() {
		RedisRateLimiter limiter = limiter(RedisTestSupport.properties(RedisTestSupport.container()));
		Probe p = probe("ip", "max", 1, 1_000_000); // the largest burst, refilling one unit per microsecond

		for (int i = 0; i < 50; i++) {
			assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();
		}
		String key = "kodicia:rl:ip:" + p.subjectHash();
		long units = Long.parseLong(raw().hget(key, "u"));
		long full = 1_000_000L * 60_000_000L; // 6e13 units, below 2^53 (9e15): exact in a Lua double
		// Exactly 50 tokens are gone; only the few microseconds between the calls (1 unit each) came back.
		assertThat(units).isBetween(full - 50L * 60_000_000L, full - 50L * 60_000_000L + 5_000_000L);
	}

	@Test
	void aFlushedScriptCacheIsReloadedTransparently() {
		RedisRateLimiter limiter = limiter(RedisTestSupport.properties(RedisTestSupport.container()));
		Probe p = probe("ip", "flush", 60, 10);
		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();

		raw().scriptFlush();

		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();
		assertThat(limiter.errors()).isZero();
	}

	@Test
	void aWrongPasswordDegradesToTheLocalLimiterWithoutAnException() {
		GenericContainer<?> c = RedisTestSupport.container();
		RedisRateLimitProperties wrong = new RedisRateLimitProperties(RedisTestSupport.url(c), "not-the-password",
				Duration.ofMillis(500), Duration.ofSeconds(2), Duration.ofSeconds(5), "kodicia:rl", Map.of());
		RedisRateLimiter limiter = limiter(wrong);
		Probe p = probe("merchant-key", "k", 60, 1);

		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();
		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isFalse(); // the local bucket enforces the limit

		assertThat(limiter.errors()).isEqualTo(1);
		assertThat(limiter.isDegraded()).isTrue();
		assertThat(warnings).hasSize(1);
		assertThat(warnings.get(0)).doesNotContain("not-the-password");
	}

	@Test
	void anUnreachableRedisDegradesQuicklyAndNeverFailsTheRequest() {
		RedisRateLimitProperties dead = new RedisRateLimitProperties("redis://127.0.0.1:1", "", Duration.ofMillis(200),
				Duration.ofMillis(300), Duration.ofSeconds(5), "kodicia:rl", Map.of("login-ip", FailurePolicy.CLOSED));
		RedisRateLimiter limiter = limiter(dead);

		long started = System.nanoTime();
		Decision merchant = limiter.acquire(List.of(probe("merchant-key", "k", 60, 5)), List.of());
		Decision login = limiter.acquire(List.of(probe("login-ip", "ip", 60, 5)), List.of());
		long millis = Duration.ofNanos(System.nanoTime() - started).toMillis();

		assertThat(merchant.allowed()).isTrue();
		assertThat(login.allowed()).isFalse();
		assertThat(login.retryAfterSeconds()).isEqualTo(5);
		assertThat(millis).isLessThan(2000); // one failed attempt, the second call did not even try
		assertThat(limiter.errors()).isEqualTo(1);
	}

	@Test
	void aRedisThatIsStoppedMidwayDegradesToTheLocalLimiter() {
		GenericContainer<?> own = RedisTestSupport.newContainer();
		own.start();
		try {
			RedisRateLimiter limiter = limiter(RedisTestSupport.properties(own));
			Probe p = probe("merchant-key", "k", 60, 2);
			assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();
			assertThat(limiter.errors()).isZero();

			own.stop();

			Decision first = limiter.acquire(List.of(p), List.of());
			Decision second = limiter.acquire(List.of(p), List.of());
			Decision third = limiter.acquire(List.of(p), List.of());
			assertThat(first.allowed()).isTrue();
			assertThat(second.allowed()).isTrue();
			assertThat(third.allowed()).isFalse(); // the local fallback has its own 2-token bucket for this subject
			assertThat(limiter.errors()).isEqualTo(1);
			assertThat(limiter.isDegraded()).isTrue();
			assertThat(limiter.fallbacks(FailurePolicy.LOCAL)).isEqualTo(3);
		}
		finally {
			own.stop();
		}
	}
}
