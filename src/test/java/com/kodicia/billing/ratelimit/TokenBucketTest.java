package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.outbox.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Integer token-bucket math with a controllable clock. One token = {@link TokenBucket#UNITS_PER_TOKEN} units, the
 * refill is {@code perMinute} units per elapsed nanosecond, so a refill never loses a fraction.
 */
class TokenBucketTest {

	static final Instant START = Instant.parse("2026-05-01T12:00:00Z");
	static final long SECOND = 1_000_000_000L;

	MutableClock clock;

	@BeforeEach
	void setUp() {
		clock = new MutableClock(START);
	}

	private static int drain(TokenBucket bucket) {
		int granted = 0;
		while (bucket.tryConsume() == 0 && granted < 10_000_000) {
			granted++;
		}
		return granted;
	}

	@Test
	void aNewBucketIsFullAndGrantsExactlyItsBurstThenRejects() {
		TokenBucket bucket = new TokenBucket(5, 60, clock);

		assertThat(bucket.isFull()).isTrue();
		assertThat(drain(bucket)).isEqualTo(5);
		assertThat(bucket.tryConsume()).isPositive();
		assertThat(bucket.availableTokens()).isZero();
	}

	@Test
	void aRejectionReportsTheNanosecondsUntilTheNextToken() {
		TokenBucket bucket = new TokenBucket(3, 60, clock); // one token per second
		drain(bucket);

		assertThat(bucket.tryConsume()).isEqualTo(SECOND);
		clock.advance(Duration.ofMillis(400));
		assertThat(bucket.tryConsume()).isEqualTo(600_000_000L);
	}

	@Test
	void exactlyOneTokenElapsedGrantsOneRequestAndOneNanosecondLessGrantsNone() {
		TokenBucket bucket = new TokenBucket(3, 60, clock);
		drain(bucket);

		clock.advance(Duration.ofNanos(SECOND - 1));
		assertThat(bucket.tryConsume()).isEqualTo(1L);

		clock.advance(Duration.ofNanos(1));
		assertThat(bucket.tryConsume()).isZero();
		assertThat(bucket.tryConsume()).isPositive();
	}

	@Test
	void fractionalRefillAccumulatesAcrossCalls() {
		TokenBucket bucket = new TokenBucket(2, 120, clock); // one token every 500 ms
		drain(bucket);

		clock.advance(Duration.ofMillis(250));
		assertThat(bucket.tryConsume()).isPositive();
		clock.advance(Duration.ofMillis(250));
		assertThat(bucket.tryConsume()).isZero();
	}

	@Test
	void aWholeMinuteRefillsExactlyTheConfiguredRateWithNoRoundingGain() {
		TokenBucket bucket = new TokenBucket(7, 7, clock); // 7 per minute, 7 burst
		assertThat(drain(bucket)).isEqualTo(7);

		clock.advance(Duration.ofMinutes(1));
		assertThat(drain(bucket)).isEqualTo(7);
		clock.advance(Duration.ofSeconds(30));
		assertThat(drain(bucket)).isEqualTo(3); // 3.5 tokens: the half token is kept, not rounded up
		clock.advance(Duration.ofSeconds(30));
		assertThat(drain(bucket)).isEqualTo(4); // 0.5 + 3.5
	}

	@Test
	void aLongIdleGapIsCappedAtTheCapacity() {
		TokenBucket bucket = new TokenBucket(10, 600, clock);
		drain(bucket);

		clock.advance(Duration.ofDays(30));

		assertThat(bucket.availableTokens()).isEqualTo(10);
		assertThat(bucket.isFull()).isTrue();
		assertThat(drain(bucket)).isEqualTo(10);
	}

	@Test
	void theLargestConfigurableValuesDoNotOverflowAcrossAHugeGap() {
		TokenBucket bucket = new TokenBucket(1_000_000, 1_000_000, clock);
		drain(bucket);

		clock.set(Instant.parse("2200-01-01T00:00:00Z"));

		assertThat(bucket.availableTokens()).isEqualTo(1_000_000);
		assertThat(bucket.tryConsume()).isZero();
	}

	@Test
	void availabilityIsNeverNegative() {
		TokenBucket bucket = new TokenBucket(2, 60, clock);
		for (int i = 0; i < 50; i++) {
			bucket.tryConsume();
			assertThat(bucket.availableTokens()).isGreaterThanOrEqualTo(0);
		}
	}

	@Test
	void aClockThatGoesBackwardsGrantsNothingExtra() {
		TokenBucket bucket = new TokenBucket(2, 60, clock);
		drain(bucket);

		clock.set(START.minus(Duration.ofHours(1)));
		assertThat(bucket.tryConsume()).isPositive();
		// the moment it went backwards is the new anchor: only the time after it counts
		clock.advance(Duration.ofSeconds(1));
		assertThat(bucket.tryConsume()).isZero();
		assertThat(bucket.tryConsume()).isPositive();
	}

	@Test
	void peekingNeverConsumes() {
		TokenBucket bucket = new TokenBucket(1, 60, clock);

		assertThat(bucket.nanosUntilAvailable()).isZero();
		assertThat(bucket.nanosUntilAvailable()).isZero();
		assertThat(bucket.tryConsume()).isZero();
		assertThat(bucket.nanosUntilAvailable()).isEqualTo(SECOND);
	}

	@Test
	void aRefundGivesOneTokenBackButNeverAboveTheCapacity() {
		TokenBucket bucket = new TokenBucket(2, 60, clock);
		bucket.tryConsume();
		bucket.refund();
		assertThat(bucket.availableTokens()).isEqualTo(2);

		bucket.refund();
		bucket.refund();
		assertThat(bucket.availableTokens()).isEqualTo(2);
	}

	@Test
	void aBucketThatWasUsedIsNotFullUntilItRefills() {
		TokenBucket bucket = new TokenBucket(5, 60, clock);
		bucket.tryConsume();
		assertThat(bucket.isFull()).isFalse();

		clock.advance(Duration.ofSeconds(1));
		assertThat(bucket.isFull()).isTrue();
	}

	@Test
	void invalidParametersAreRejected() {
		assertThatThrownBy(() -> new TokenBucket(0, 60, clock)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new TokenBucket(5, 0, clock)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new TokenBucket(1_000_001, 60, clock)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new TokenBucket(5, 1_000_001, clock)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void manyThreadsNeverGrantMoreThanTheCapacity() throws Exception {
		int capacity = 100;
		TokenBucket bucket = new TokenBucket(capacity, 1, clock); // the clock never moves: no refill at all
		int threads = 32;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch start = new CountDownLatch(1);
		AtomicInteger granted = new AtomicInteger();
		for (int t = 0; t < threads; t++) {
			pool.submit(() -> {
				start.await();
				for (int i = 0; i < 1_000; i++) {
					if (bucket.tryConsume() == 0) {
						granted.incrementAndGet();
					}
				}
				return null;
			});
		}
		start.countDown();
		pool.shutdown();
		assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();

		assertThat(granted.get()).isEqualTo(capacity);
		assertThat(bucket.availableTokens()).isZero();
	}

	@Test
	void concurrentConsumptionWhileTheClockAdvancesNeverExceedsCapacityPlusRefill() throws Exception {
		TokenBucket bucket = new TokenBucket(50, 60, clock); // 1 token per second
		int threads = 16;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		AtomicInteger granted = new AtomicInteger();
		CountDownLatch start = new CountDownLatch(1);
		for (int t = 0; t < threads; t++) {
			pool.submit(() -> {
				start.await();
				for (int i = 0; i < 500; i++) {
					if (bucket.tryConsume() == 0) {
						granted.incrementAndGet();
					}
				}
				return null;
			});
		}
		start.countDown();
		for (int i = 0; i < 5; i++) {
			clock.advance(Duration.ofSeconds(1));
		}
		pool.shutdown();
		assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();

		assertThat(granted.get()).isBetween(50, 55);
	}
}
