package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.MutableClock;
import com.kodicia.billing.ratelimit.RateLimiterRegistry.Decision;
import com.kodicia.billing.ratelimit.RateLimiterRegistry.Probe;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RateLimiterRegistryTest {

	static final Instant START = Instant.parse("2026-05-01T12:00:00Z");

	MutableClock clock;
	InMemoryRateLimitStats stats;
	RateLimiterRegistry registry;
	SubjectHasher hasher = new SubjectHasher(null);

	@BeforeEach
	void setUp() {
		clock = new MutableClock(START);
		stats = new InMemoryRateLimitStats();
		registry = new RateLimiterRegistry(clock, 20, stats);
	}

	private Probe probe(String bucket, String subject, int perMinute, int burst) {
		return new Probe(bucket, hasher.hash(subject), perMinute, burst);
	}

	@Test
	void aSingleBucketGrantsItsBurstThenLimitsWithARetryAfterOfAtLeastOneSecond() {
		Probe p = probe("merchant-key", "key-1", 60, 3);

		for (int i = 0; i < 3; i++) {
			assertThat(registry.acquire(List.of(p), List.of()).allowed()).isTrue();
		}
		Decision limited = registry.acquire(List.of(p), List.of());

		assertThat(limited.allowed()).isFalse();
		assertThat(limited.retryAfterSeconds()).isEqualTo(1);
		assertThat(limited.limitedBuckets()).containsExactly("merchant-key");
	}

	@Test
	void differentSubjectsAndDifferentBucketNamesAreIndependent() {
		Probe a = probe("merchant-key", "a", 60, 1);
		Probe b = probe("merchant-key", "b", 60, 1);
		Probe c = probe("widget-token", "a", 60, 1);

		assertThat(registry.acquire(List.of(a), List.of()).allowed()).isTrue();
		assertThat(registry.acquire(List.of(a), List.of()).allowed()).isFalse();
		assertThat(registry.acquire(List.of(b), List.of()).allowed()).isTrue();
		assertThat(registry.acquire(List.of(c), List.of()).allowed()).isTrue();
	}

	@Test
	void theBucketRefillsWithTheClock() {
		Probe p = probe("ip", "10.0.0.1", 60, 1);
		registry.acquire(List.of(p), List.of());
		assertThat(registry.acquire(List.of(p), List.of()).allowed()).isFalse();

		clock.advance(Duration.ofSeconds(1));

		assertThat(registry.acquire(List.of(p), List.of()).allowed()).isTrue();
	}

	@Test
	void severalBucketsConsumeAllOrNone() {
		Probe wide = probe("ip", "10.0.0.1", 60, 5);
		Probe narrow = probe("login-ip", "10.0.0.1", 60, 1);

		assertThat(registry.acquire(List.of(wide, narrow), List.of()).allowed()).isTrue(); // wide 4, narrow 0
		Decision rejected = registry.acquire(List.of(wide, narrow), List.of());
		assertThat(rejected.allowed()).isFalse();
		assertThat(rejected.limitedBuckets()).containsExactly("login-ip");

		// the rejected request did not drain the wide bucket: 4 tokens are still there
		for (int i = 0; i < 4; i++) {
			assertThat(registry.acquire(List.of(wide), List.of()).allowed()).as("token %d", i).isTrue();
		}
		assertThat(registry.acquire(List.of(wide), List.of()).allowed()).isFalse();
	}

	@Test
	void aCheckOnlyBucketBlocksButIsNeverConsumedNorCreated() {
		Probe charged = probe("merchant-key", "k", 60, 5);
		Probe exhausted = probe("merchant-invalid-ip", "10.0.0.1", 60, 1);
		registry.acquire(List.of(exhausted), List.of());
		int before = registry.size();

		Decision rejected = registry.acquire(List.of(charged), List.of(exhausted));

		assertThat(rejected.allowed()).isFalse();
		assertThat(rejected.limitedBuckets()).containsExactly("merchant-invalid-ip");
		assertThat(registry.size()).isEqualTo(before); // the charged bucket was never even created
		// a check-only probe of a subject never seen is allowed and creates nothing
		Probe unseen = probe("merchant-invalid-ip", "10.9.9.9", 60, 1);
		assertThat(registry.acquire(List.of(charged), List.of(unseen)).allowed()).isTrue();
		assertThat(registry.size()).isEqualTo(before + 1);
	}

	@Test
	void theRetryAfterIsTheLongestWaitOfTheEmptyBuckets() {
		Probe fast = probe("ip", "x", 60, 1); // 1 s per token
		Probe slow = probe("login-ip", "x", 6, 1); // 10 s per token
		registry.acquire(List.of(fast, slow), List.of());

		Decision rejected = registry.acquire(List.of(fast, slow), List.of());

		assertThat(rejected.limitedBuckets()).containsExactlyInAnyOrder("ip", "login-ip");
		assertThat(rejected.retryAfterSeconds()).isEqualTo(10);
	}

	@Test
	void retryAfterIsWholeSecondsRoundedUpWithinOneAndThreeThousandSixHundred() {
		assertThat(RateLimiterRegistry.retryAfterSeconds(0)).isEqualTo(1);
		assertThat(RateLimiterRegistry.retryAfterSeconds(1)).isEqualTo(1);
		assertThat(RateLimiterRegistry.retryAfterSeconds(1_000_000_000L)).isEqualTo(1);
		assertThat(RateLimiterRegistry.retryAfterSeconds(1_000_000_001L)).isEqualTo(2);
		assertThat(RateLimiterRegistry.retryAfterSeconds(59_500_000_000L)).isEqualTo(60);
		assertThat(RateLimiterRegistry.retryAfterSeconds(3_600_000_000_000L)).isEqualTo(3600);
		assertThat(RateLimiterRegistry.retryAfterSeconds(Long.MAX_VALUE)).isEqualTo(3600);
	}

	@Test
	void keysNeverContainTheClearSubject() {
		String email = "alice.secret@example.com";
		String apiKey = "kod_SUPERSECRETAPIKEYVALUE";
		registry.acquire(List.of(probe("login-ip", email, 60, 5), probe("merchant-key", apiKey, 60, 5),
				probe("ip", "203.0.113.77", 60, 5)), List.of());

		Set<String> keys = registry.keys();

		assertThat(keys).hasSize(3);
		assertThat(keys).allSatisfy(key -> {
			assertThat(key).doesNotContain("alice").doesNotContain("example.com").doesNotContain("SUPERSECRET")
					.doesNotContain("203.0.113.77");
			assertThat(key).matches("[a-z-]+:[A-Za-z0-9_-]{22}");
		});
	}

	@Test
	void sweepDropsFullBucketsAndKeepsTheOnesStillRecovering() {
		Probe used = probe("merchant-key", "used", 60, 10);
		Probe busy = probe("merchant-key", "busy", 60, 10);
		for (int i = 0; i < 10; i++) {
			registry.acquire(List.of(used), List.of());
			registry.acquire(List.of(busy), List.of());
		}
		assertThat(registry.sweep()).isZero(); // both are empty: nothing to drop

		clock.advance(Duration.ofSeconds(5));
		assertThat(registry.sweep()).isZero(); // half way there

		clock.advance(Duration.ofSeconds(4));
		registry.acquire(List.of(busy), List.of()); // touched again
		clock.advance(Duration.ofSeconds(1));

		assertThat(registry.sweep()).isEqualTo(1); // used is full again, busy lost a token a moment ago
		assertThat(registry.size()).isEqualTo(1);
		clock.advance(Duration.ofSeconds(2));
		assertThat(registry.sweep()).isEqualTo(1);
		assertThat(registry.size()).isZero();
	}

	@Test
	void aUniqueKeyFloodKeepsTheMapAtOrBelowTheHardCap() {
		for (int i = 0; i < 1_000; i++) {
			Decision decision = registry.acquire(List.of(probe("merchant-key", "flood-" + i, 1, 5)), List.of());
			assertThat(decision.allowed()).as("the current request is still evaluated (%d)", i).isTrue();
			assertThat(registry.size()).isLessThanOrEqualTo(registry.maxEntries());
		}
		assertThat(registry.maxEntries()).isEqualTo(20);
	}

	@Test
	void atTheCapTheOldestIdleEntriesGoFirstAndTheNewestSurvives() {
		for (int i = 0; i < 20; i++) {
			registry.acquire(List.of(probe("merchant-key", "e" + i, 1, 5)), List.of());
			clock.advance(Duration.ofSeconds(1)); // 1 per minute refill: every entry stays non-full
		}
		assertThat(registry.size()).isEqualTo(20);
		String oldest = key("merchant-key", "e0");
		String newest = key("merchant-key", "e19");

		Decision decision = registry.acquire(List.of(probe("merchant-key", "newcomer", 1, 5)), List.of());

		assertThat(decision.allowed()).isTrue();
		assertThat(registry.size()).isLessThanOrEqualTo(20);
		assertThat(registry.keys()).doesNotContain(oldest).contains(newest).contains(key("merchant-key", "newcomer"));
	}

	@Test
	void atTheCapFullBucketsAreEvictedBeforeBucketsWithRealState() {
		for (int i = 0; i < 20; i++) {
			registry.acquire(List.of(probe("merchant-key", "e" + i, 1, 5)), List.of());
			clock.advance(Duration.ofSeconds(1));
		}
		// e10 is the only one that is full again (its token was given back): it carries no state worth keeping
		Probe e10 = probe("merchant-key", "e10", 1, 5);
		registry.refund(e10);
		assertThat(registry.size()).isEqualTo(20);

		registry.acquire(List.of(probe("merchant-key", "newcomer", 1, 5)), List.of());

		// a batch of 10% of the cap (2 entries) goes: the full bucket first, then the oldest one
		assertThat(registry.keys()).doesNotContain(key("merchant-key", "e10")).doesNotContain(key("merchant-key", "e0"))
				.contains(key("merchant-key", "e1")).contains(key("merchant-key", "e19"));
	}

	@Test
	void aConcurrentUniqueKeyFloodStaysBoundedByTheCapPlusTheInFlightThreads() throws Exception {
		int threads = 16;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch start = new CountDownLatch(1);
		AtomicInteger denied = new AtomicInteger();
		for (int t = 0; t < threads; t++) {
			int id = t;
			pool.submit(() -> {
				start.await();
				for (int i = 0; i < 2_000; i++) {
					if (!registry.acquire(List.of(probe("merchant-key", "t" + id + "-" + i, 1, 5)), List.of())
							.allowed()) {
						denied.incrementAndGet();
					}
				}
				return null;
			});
		}
		start.countDown();
		pool.shutdown();
		assertThat(pool.awaitTermination(60, TimeUnit.SECONDS)).isTrue();

		assertThat(denied.get()).isZero();
		assertThat(registry.size()).isLessThanOrEqualTo(20 + threads);
	}

	@Test
	void statsCountAllowedPerChargedBucketAndLimitedOnlyForTheBucketsThatRejected() {
		Probe wide = probe("ip", "1", 60, 5);
		Probe narrow = probe("login-ip", "1", 60, 1);

		registry.acquire(List.of(wide, narrow), List.of()); // allowed for both
		registry.acquire(List.of(wide, narrow), List.of()); // rejected by login-ip only

		assertThat(stats.allowed("ip")).isEqualTo(1);
		assertThat(stats.allowed("login-ip")).isEqualTo(1);
		assertThat(stats.limited("login-ip")).isEqualTo(1);
		assertThat(stats.limited("ip")).isZero();
	}

	@Test
	void chargeConsumesOneTokenWithoutAnyDecision() {
		Probe p = probe("merchant-invalid-ip", "10.0.0.1", 60, 2);

		registry.charge(p);
		registry.charge(p);
		registry.charge(p); // already empty: ignored, never throws

		assertThat(registry.acquire(List.of(), List.of(p)).allowed()).isFalse();
	}

	@Test
	void clearForgetsEverything() {
		registry.acquire(List.of(probe("ip", "a", 60, 1)), List.of());
		registry.clear();

		assertThat(registry.size()).isZero();
		assertThat(registry.acquire(List.of(probe("ip", "a", 60, 1)), List.of()).allowed()).isTrue();
	}

	private String key(String bucket, String subject) {
		return bucket + ":" + hasher.hash(subject);
	}
}
