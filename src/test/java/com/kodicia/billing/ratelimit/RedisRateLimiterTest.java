package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.MutableClock;
import com.kodicia.billing.ratelimit.RateLimiterRegistry.Decision;
import com.kodicia.billing.ratelimit.RateLimiterRegistry.Probe;
import com.kodicia.billing.ratelimit.RedisRateLimitProperties.FailurePolicy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The Redis adapter without a Redis: a scripted executor answers (or fails), so what is checked here is what the adapter
 * sends, how it reads the answer and, above all, what it does when Redis does not answer. The bucket arithmetic itself is
 * proven against a real Redis by {@code PgRedisRateLimiterTest}.
 */
class RedisRateLimiterTest {

	static final Instant START = Instant.parse("2026-05-01T12:00:00Z");

	MutableClock clock;
	InMemoryRateLimitStats stats;
	InMemoryRateLimitStats fallbackStats;
	RateLimiterRegistry fallback;
	List<String> warnings;
	ScriptedExecutor redis;
	SubjectHasher hasher = new SubjectHasher(null);

	@BeforeEach
	void setUp() {
		clock = new MutableClock(START);
		stats = new InMemoryRateLimitStats();
		fallbackStats = new InMemoryRateLimitStats();
		fallback = new RateLimiterRegistry(clock, 1000, fallbackStats);
		warnings = new ArrayList<>();
		redis = new ScriptedExecutor();
	}

	/** Records every call and answers with the next scripted reply, or fails when {@code failing} is set. */
	static final class ScriptedExecutor implements RedisScriptExecutor {

		final List<Call> calls = new ArrayList<>();
		final List<List<Long>> replies = new ArrayList<>();
		RuntimeException failure;

		record Call(String script, List<String> keys, List<String> args) {
		}

		@Override
		public List<Long> eval(String script, List<String> keys, List<String> args) {
			calls.add(new Call(script, keys, args));
			if (failure != null) {
				throw failure;
			}
			return replies.isEmpty() ? List.of(1L, 0L) : replies.remove(0);
		}
	}

	RedisRateLimiter limiter(RedisRateLimitProperties properties) {
		return new RedisRateLimiter(redis, fallback, stats, properties, clock, warnings::add);
	}

	RedisRateLimiter limiter() {
		return limiter(RedisRateLimitProperties.defaults());
	}

	Probe probe(String bucket, String subject, int perMinute, int burst) {
		return new Probe(bucket, hasher.hash(subject), perMinute, burst);
	}

	@Test
	void anAcquireIsOneScriptCallWithNamespacedHashedKeysAndTheRatesInOrder() {
		Probe charge = probe("merchant-key", "secret-api-key", 600, 100);
		Probe check = probe("merchant-invalid-ip", "203.0.113.9", 60, 60);
		redis.replies.add(List.of(1L, 0L, 0L, 0L));

		Decision decision = limiter().acquire(List.of(charge), List.of(check));

		assertThat(decision.allowed()).isTrue();
		assertThat(redis.calls).hasSize(1);
		ScriptedExecutor.Call call = redis.calls.get(0);
		assertThat(call.keys()).containsExactly("kodicia:rl:" + charge.bucket() + ":" + charge.subjectHash(),
				"kodicia:rl:" + check.bucket() + ":" + check.subjectHash());
		assertThat(call.args()).containsExactly("acquire", "1", "1", "600", "100", "60", "60");
		assertThat(String.join("|", call.keys())).doesNotContain("secret-api-key").doesNotContain("203.0.113.9");
		assertThat(call.script()).isEqualTo(RedisRateLimiter.SCRIPT);
	}

	@Test
	void aGrantIsCountedPerChargedBucketAndNothingTouchesTheLocalFallback() {
		redis.replies.add(List.of(1L, 0L, 0L, 0L));

		limiter().acquire(List.of(probe("ip", "a", 60, 60), probe("merchant-key", "k", 60, 60)), List.of());

		assertThat(stats.allowed("ip")).isEqualTo(1);
		assertThat(stats.allowed("merchant-key")).isEqualTo(1);
		assertThat(fallbackStats.snapshot()).isEmpty();
	}

	@Test
	void aRejectionNamesTheLimitedBucketsAndRoundsTheLongestWaitUpToSeconds() {
		Probe ip = probe("ip", "a", 60, 60);
		Probe key = probe("merchant-key", "k", 60, 60);
		redis.replies.add(List.of(0L, 1_500_000L, 0L, 1L)); // 1.5 s, only the second bucket is empty

		Decision decision = limiter().acquire(List.of(ip, key), List.of());

		assertThat(decision.allowed()).isFalse();
		assertThat(decision.limitedBuckets()).containsExactly("merchant-key");
		assertThat(decision.retryAfterSeconds()).isEqualTo(2);
		assertThat(stats.limited("merchant-key")).isEqualTo(1);
		assertThat(stats.limited("ip")).isZero();
	}

	@Test
	void theRetryAfterIsClampedLikeTheInMemoryOne() {
		redis.replies.add(List.of(0L, 1L, 1L));
		redis.replies.add(List.of(0L, 9_999_000_000_000L, 1L));

		assertThat(limiter().acquire(List.of(probe("ip", "a", 1, 1)), List.of()).retryAfterSeconds()).isEqualTo(1);
		assertThat(limiter().acquire(List.of(probe("ip", "a", 1, 1)), List.of()).retryAfterSeconds()).isEqualTo(3600);
	}

	@Test
	void chargeAndRefundUseTheirOwnModes() {
		Probe p = probe("merchant-invalid-ip", "ip", 60, 60);
		redis.replies.add(List.of(1L, 0L, 0L));
		redis.replies.add(List.of(0L, 1_000L, 1L));

		RedisRateLimiter limiter = limiter();
		assertThat(limiter.charge(p)).isTrue();
		assertThat(limiter.charge(p)).isFalse();
		limiter.refund(p);

		assertThat(redis.calls).extracting(c -> c.args().get(0)).containsExactly("charge", "charge", "refund");
		assertThat(redis.calls.get(0).args()).containsExactly("charge", "1", "0", "60", "60");
	}

	@Test
	void whenRedisFailsTheLocalLimiterDecidesAndNoExceptionEscapes() {
		redis.failure = new IllegalStateException("connection to redis.internal:6379 with password hunter2 refused");
		RedisRateLimiter limiter = limiter();
		Probe p = probe("merchant-key", "k", 60, 2);

		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();
		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();
		Decision third = limiter.acquire(List.of(p), List.of());

		assertThat(third.allowed()).isFalse(); // the local in-process bucket enforces the limit
		assertThat(fallbackStats.allowed("merchant-key")).isEqualTo(2);
		assertThat(limiter.errors()).isEqualTo(1);
		assertThat(limiter.fallbacks(FailurePolicy.LOCAL)).isEqualTo(3);
		assertThat(limiter.isDegraded()).isTrue();
	}

	@Test
	void theCircuitStaysOpenForTheBackoffWithoutCallingRedisThenTriesAgain() {
		redis.failure = new IllegalStateException("down");
		RedisRateLimiter limiter = limiter();
		Probe p = probe("ip", "a", 6000, 6000);

		limiter.acquire(List.of(p), List.of());
		limiter.acquire(List.of(p), List.of());
		limiter.acquire(List.of(p), List.of());
		assertThat(redis.calls).hasSize(1);

		clock.advance(Duration.ofSeconds(4));
		limiter.acquire(List.of(p), List.of());
		assertThat(redis.calls).hasSize(1);
		assertThat(limiter.isDegraded()).isTrue();

		clock.advance(Duration.ofSeconds(2));
		assertThat(limiter.isDegraded()).isFalse();
		limiter.acquire(List.of(p), List.of());
		assertThat(redis.calls).hasSize(2);
		assertThat(limiter.errors()).isEqualTo(2);
	}

	@Test
	void whenRedisComesBackTheLimiterUsesItAgain() {
		redis.failure = new IllegalStateException("down");
		RedisRateLimiter limiter = limiter();
		Probe p = probe("ip", "a", 6000, 6000);
		limiter.acquire(List.of(p), List.of());

		redis.failure = null;
		clock.advance(Duration.ofSeconds(6));
		redis.replies.add(List.of(0L, 2_000_000L, 1L));
		Decision decision = limiter.acquire(List.of(p), List.of());

		assertThat(decision.allowed()).isFalse(); // the answer came from Redis, not from the (empty-handed) local bucket
		assertThat(decision.retryAfterSeconds()).isEqualTo(2);
		assertThat(limiter.isDegraded()).isFalse();
	}

	@Test
	void aMalformedAnswerCountsAsAFailureNotAnException() {
		redis.replies.add(List.of(7L)); // too short and not 0/1
		RedisRateLimiter limiter = limiter();

		Decision decision = limiter.acquire(List.of(probe("ip", "a", 60, 60)), List.of());

		assertThat(decision.allowed()).isTrue(); // decided locally
		assertThat(limiter.errors()).isEqualTo(1);
	}

	@Test
	void aFamilyConfiguredClosedAnswersLimitedWithTheBackoffAsRetryAfterWhileRedisIsDown() {
		redis.failure = new IllegalStateException("down");
		RedisRateLimiter limiter = limiter(RedisRateLimitProperties.defaults()
				.withFailurePolicy(Map.of("login-ip", FailurePolicy.CLOSED)));

		Decision login = limiter.acquire(List.of(probe("login-ip", "ip", 60, 60)), List.of());
		Decision merchant = limiter.acquire(List.of(probe("merchant-key", "k", 60, 60)), List.of());
		Decision mixed = limiter.acquire(
				List.of(probe("ip", "ip", 60, 60), probe("login-ip", "ip", 60, 60)), List.of());

		assertThat(login.allowed()).isFalse();
		assertThat(login.limitedBuckets()).containsExactly("login-ip");
		assertThat(login.retryAfterSeconds()).isEqualTo(5);
		assertThat(merchant.allowed()).isTrue(); // the other families degrade to the local limiter
		assertThat(mixed.allowed()).isFalse(); // one closed family closes the whole request
		assertThat(limiter.fallbacks(FailurePolicy.CLOSED)).isEqualTo(2);
		assertThat(limiter.fallbacks(FailurePolicy.LOCAL)).isEqualTo(1);
	}

	@Test
	void aClosedFamilyRefusesAChargeWhileRedisIsDown() {
		redis.failure = new IllegalStateException("down");
		RedisRateLimiter limiter = limiter(RedisRateLimitProperties.defaults()
				.withFailurePolicy(Map.of("merchant-invalid-ip", FailurePolicy.CLOSED)));

		assertThat(limiter.charge(probe("merchant-invalid-ip", "ip", 60, 60))).isFalse();
	}

	@Test
	void refundNeverThrowsWhenRedisFailsButItCountsAsAnError() {
		redis.failure = new IllegalStateException("down");
		RedisRateLimiter limiter = limiter();

		limiter.refund(probe("ip", "a", 60, 60));

		assertThat(limiter.errors()).isEqualTo(1);
		assertThat(limiter.isDegraded()).isTrue();
	}

	@Test
	void failuresAreLoggedOncePerIntervalWithTheExceptionClassOnly() {
		redis.failure = new IllegalStateException("connection to redis.internal:6379 with password hunter2 refused");
		RedisRateLimiter limiter = limiter();
		Probe p = probe("ip", "a", 60, 60);

		for (int i = 0; i < 4; i++) {
			limiter.acquire(List.of(p), List.of());
			clock.advance(Duration.ofSeconds(6)); // every call finds the circuit closed and fails again
		}

		assertThat(warnings).hasSize(1);
		assertThat(warnings.get(0)).contains("IllegalStateException").doesNotContain("hunter2")
				.doesNotContain("redis.internal");
		clock.advance(Duration.ofMinutes(1));
		limiter.acquire(List.of(p), List.of());
		assertThat(warnings).hasSize(2);
		assertThat(warnings.get(1)).contains("suppressed");
	}

	@Test
	void theCountersStartAtZero() {
		RedisRateLimiter limiter = limiter();

		assertThat(limiter.errors()).isZero();
		assertThat(limiter.fallbacks(FailurePolicy.LOCAL)).isZero();
		assertThat(limiter.fallbacks(FailurePolicy.CLOSED)).isZero();
		assertThat(limiter.isDegraded()).isFalse();
	}
}
