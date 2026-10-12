package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.ratelimit.RateLimiterRegistry.Decision;
import com.kodicia.billing.ratelimit.RateLimiterRegistry.Probe;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * What every {@link RateLimiter} adapter must do, whatever keeps the buckets. Only behaviour that does not depend on how
 * much time passes (the in-memory adapter runs on a test clock, the Redis one on the Redis server's clock). Subjects are
 * random per test so a shared Redis never leaks counters from one test into another.
 */
abstract class RateLimiterContractTest {

	private final SubjectHasher hasher = new SubjectHasher(null);

	abstract RateLimiter limiter();

	Probe probe(String bucket, String subject, int perMinute, int burst) {
		return new Probe(bucket, hasher.hash(subject + UUID.randomUUID()), perMinute, burst);
	}

	@Test
	void aBucketGrantsItsBurstThenRejectsWithARetryAfterOfAtLeastOneSecond() {
		RateLimiter limiter = limiter();
		Probe p = probe("merchant-key", "key", 60, 3);

		for (int i = 0; i < 3; i++) {
			assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();
		}
		Decision limited = limiter.acquire(List.of(p), List.of());

		assertThat(limited.allowed()).isFalse();
		assertThat(limited.retryAfterSeconds()).isBetween(1L, 3600L);
		assertThat(limited.limitedBuckets()).containsExactly("merchant-key");
	}

	@Test
	void aSlowRateReportsTheWholeWaitRoundedUpToSeconds() {
		RateLimiter limiter = limiter();
		Probe p = probe("login-ip", "ip", 2, 1); // one token every 30 seconds

		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();
		Decision limited = limiter.acquire(List.of(p), List.of());

		assertThat(limited.allowed()).isFalse();
		assertThat(limited.retryAfterSeconds()).isBetween(29L, 30L);
	}

	@Test
	void subjectsAndBucketNamesAreIndependent() {
		RateLimiter limiter = limiter();
		Probe a = probe("merchant-key", "a", 60, 1);
		Probe b = probe("merchant-key", "b", 60, 1);

		assertThat(limiter.acquire(List.of(a), List.of()).allowed()).isTrue();
		assertThat(limiter.acquire(List.of(b), List.of()).allowed()).isTrue();
		assertThat(limiter.acquire(List.of(a), List.of()).allowed()).isFalse();
	}

	@Test
	void aRejectedRequestTakesNothingFromTheOtherBuckets() {
		RateLimiter limiter = limiter();
		Probe wide = probe("ip", "shared", 60, 5);
		Probe narrow = probe("merchant-key", "own", 60, 1);

		assertThat(limiter.acquire(List.of(narrow), List.of()).allowed()).isTrue();
		for (int i = 0; i < 20; i++) {
			Decision rejected = limiter.acquire(List.of(wide, narrow), List.of());
			assertThat(rejected.allowed()).isFalse();
			assertThat(rejected.limitedBuckets()).containsExactly("merchant-key");
		}

		for (int i = 0; i < 5; i++) {
			assertThat(limiter.acquire(List.of(wide), List.of()).allowed()).as("wide token %d", i).isTrue();
		}
		assertThat(limiter.acquire(List.of(wide), List.of()).allowed()).isFalse();
	}

	@Test
	void aCheckOnlyBucketRejectsOnlyWhenEmptyAndIsNeverConsumed() {
		RateLimiter limiter = limiter();
		Probe charge = probe("merchant-key", "key", 60, 10);
		Probe check = probe("merchant-invalid-ip", "ip", 60, 2);

		for (int i = 0; i < 5; i++) {
			assertThat(limiter.acquire(List.of(charge), List.of(check)).allowed()).isTrue();
		}
		assertThat(limiter.charge(check)).isTrue();
		assertThat(limiter.charge(check)).isTrue();
		assertThat(limiter.charge(check)).isFalse();

		Decision rejected = limiter.acquire(List.of(charge), List.of(check));

		assertThat(rejected.allowed()).isFalse();
		assertThat(rejected.limitedBuckets()).containsExactly("merchant-invalid-ip");
	}

	@Test
	void aRequestRejectedByACheckBucketDoesNotConsumeTheChargedBucket() {
		RateLimiter limiter = limiter();
		Probe charge = probe("merchant-key", "key", 60, 2);
		Probe check = probe("merchant-invalid-ip", "ip", 60, 1);
		assertThat(limiter.charge(check)).isTrue();

		for (int i = 0; i < 10; i++) {
			assertThat(limiter.acquire(List.of(charge), List.of(check)).allowed()).isFalse();
		}

		assertThat(limiter.acquire(List.of(charge), List.of()).allowed()).isTrue();
		assertThat(limiter.acquire(List.of(charge), List.of()).allowed()).isTrue();
		assertThat(limiter.acquire(List.of(charge), List.of()).allowed()).isFalse();
	}

	@Test
	void chargeTakesATokenWhenThereIsOneAndNeverGoesIntoDebt() {
		RateLimiter limiter = limiter();
		Probe p = probe("merchant-invalid-ip", "ip", 60, 2);

		assertThat(limiter.charge(p)).isTrue();
		assertThat(limiter.charge(p)).isTrue();
		assertThat(limiter.charge(p)).isFalse();
		assertThat(limiter.charge(p)).isFalse();
	}

	@Test
	void refundGivesATokenBackButNeverAboveTheCapacityAndNeverCreatesABucket() {
		RateLimiter limiter = limiter();
		Probe p = probe("merchant-key", "key", 60, 2);

		limiter.refund(p); // no bucket yet: nothing happens
		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();
		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();
		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isFalse();

		limiter.refund(p);
		limiter.refund(p);
		limiter.refund(p);

		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();
		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isTrue();
		assertThat(limiter.acquire(List.of(p), List.of()).allowed()).isFalse();
	}

	@Test
	void everyEmptyBucketIsReportedAndTheLongestWaitWins() {
		RateLimiter limiter = limiter();
		Probe fast = probe("ip", "a", 60, 1);
		Probe slow = probe("login-ip", "a", 2, 1);
		assertThat(limiter.acquire(List.of(fast, slow), List.of()).allowed()).isTrue();

		Decision rejected = limiter.acquire(List.of(fast, slow), List.of());

		assertThat(rejected.allowed()).isFalse();
		assertThat(rejected.limitedBuckets()).containsExactlyInAnyOrder("ip", "login-ip");
		assertThat(rejected.retryAfterSeconds()).isBetween(29L, 30L);
	}
}
