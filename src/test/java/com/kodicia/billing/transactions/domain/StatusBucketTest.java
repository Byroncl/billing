package com.kodicia.billing.transactions.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;

/**
 * The arithmetic of the status-query token bucket (pure, no database): continuous refill, a small burst capacity, bounded
 * debt used to reserve future tokens, and no precision lost when the bucket is read very often.
 */
class StatusBucketTest {

	static final Instant T0 = Instant.parse("2026-10-07T10:00:00Z");

	private static BigDecimal tokens(String value) {
		return new BigDecimal(value);
	}

	private static StatusBucket bucket(String tokens) {
		return StatusBucket.of(tokens(tokens), T0);
	}

	@Test
	void theCapacityIsTheBurstOrTheBudgetWhicheverIsSmaller() {
		assertThat(StatusBucket.BURST).isEqualTo(5);
		assertThat(StatusBucket.capacity(25)).isEqualTo(5);
		assertThat(StatusBucket.capacity(5)).isEqualTo(5);
		assertThat(StatusBucket.capacity(3)).isEqualTo(3);
		assertThat(StatusBucket.capacity(1)).isEqualTo(1);
	}

	@Test
	void aNewBucketIsFullAndRemembersTheInstantInWholeMicroseconds() {
		StatusBucket full = StatusBucket.full(25, T0.plusNanos(1_234_567));

		assertThat(full.tokens()).isEqualByComparingTo("5");
		assertThat(full.refilledAt()).isEqualTo(T0.plusNanos(1_234_000).truncatedTo(ChronoUnit.MICROS));
		assertThat(full.hasToken()).isTrue();
		assertThat(StatusBucket.full(3, T0).tokens()).as("a small budget has a small burst").isEqualByComparingTo("3");
	}

	@Test
	void theBucketRefillsContinuouslyAtTheBudgetRate() {
		StatusBucket empty = bucket("0");

		assertThat(empty.refill(25, T0.plusMillis(2400)).tokens()).as("25 per minute = one token per 2.4 s")
				.isEqualByComparingTo("1");
		assertThat(empty.refill(25, T0.plusMillis(1200)).tokens()).isEqualByComparingTo("0.5");
		assertThat(empty.refill(60, T0.plusSeconds(3)).tokens()).as("60 per minute = one per second")
				.isEqualByComparingTo("3");
		assertThat(empty.refill(25, T0.plusSeconds(1)).refilledAt()).as("the refill instant moves with the time used")
				.isAfter(T0).isBeforeOrEqualTo(T0.plusSeconds(1));
	}

	@Test
	void theBucketNeverHoldsMoreThanItsCapacity() {
		assertThat(bucket("4.5").refill(25, T0.plus(Duration.ofMinutes(10))).tokens()).isEqualByComparingTo("5");
		assertThat(bucket("4.5").refill(25, T0.plus(Duration.ofMinutes(10))).refilledAt())
				.isEqualTo(T0.plus(Duration.ofMinutes(10)));
		assertThat(bucket("5").refill(25, T0.plusSeconds(1)).tokens()).isEqualByComparingTo("5");
		assertThat(bucket("9").refill(3, T0).tokens()).as("a lowered budget lowers the stored tokens").isEqualByComparingTo("3");
		assertThat(bucket("0").refill(25, T0.plus(Duration.ofDays(365 * 50))).tokens()).as("no overflow after years idle")
				.isEqualByComparingTo("5");
	}

	@Test
	void readingTheBucketVeryOftenLosesNothing() {
		StatusBucket b = bucket("0");
		Instant t = T0;
		for (int i = 0; i < 10_000; i++) {
			t = t.plusMillis(1);
			b = b.refill(25, t);
		}

		// 10 s at 25 per minute = 4.1666... tokens; stored with 4 decimals, floored.
		assertThat(b.tokens()).isBetween(tokens("4.1664"), tokens("4.1667"));
	}

	@Test
	void timeGoingBackwardsChangesNothing() {
		StatusBucket b = bucket("2");

		assertThat(b.refill(25, T0.minusSeconds(30))).isEqualTo(b);
	}

	@Test
	void withdrawingTakesOneTokenAndMayGoIntoDebt() {
		StatusBucket b = StatusBucket.full(25, T0);
		for (int i = 0; i < 5; i++) {
			assertThat(b.hasToken()).isTrue();
			b = b.withdraw();
		}

		assertThat(b.tokens()).isEqualByComparingTo("0");
		assertThat(b.hasToken()).isFalse();
		assertThat(b.withdraw().tokens()).as("debt: a token promised for later").isEqualByComparingTo("-1");
		assertThat(bucket("0.9999").hasToken()).isFalse();
		assertThat(bucket("1").hasToken()).isTrue();
	}

	@Test
	void theWaitForATokenIsTheTimeTheDebtNeedsToBeRepaidPlusOneToken() {
		assertThat(bucket("1").waitForToken(25)).isEqualTo(Duration.ZERO);
		assertThat(bucket("3").waitForToken(25)).isEqualTo(Duration.ZERO);
		assertThat(bucket("0").waitForToken(25)).as("one refill interval").isEqualTo(Duration.ofMillis(2400));
		assertThat(bucket("0.5").waitForToken(25)).isEqualTo(Duration.ofMillis(1200));
		assertThat(bucket("-1").waitForToken(25)).as("one more interval for each token owed").isEqualTo(Duration.ofMillis(4800));
		assertThat(bucket("-10").waitForToken(25)).isEqualTo(Duration.ofMillis(26_400));
		assertThat(bucket("0").waitForToken(1)).isEqualTo(Duration.ofSeconds(60));
		assertThat(bucket("0").waitForToken(7)).as("rounded UP to the microsecond: never early")
				.isEqualTo(Duration.of(8_571_429, ChronoUnit.MICROS));
	}

	@Test
	void aProviderRateLimitPutsTheBucketIntoDebtOfThePenaltyButNeverDeeper() {
		// 30 s of refill at 25 per minute = 12.5 tokens of debt.
		StatusBucket penalized = bucket("3").penalized(25, T0, Duration.ofSeconds(30));
		assertThat(penalized.tokens()).isEqualByComparingTo("-12.5");
		assertThat(penalized.refilledAt()).isEqualTo(T0);
		assertThat(penalized.waitForToken(25)).as("the next check waits for the debt and one token")
				.isEqualTo(Duration.ofMillis(32_400));

		assertThat(bucket("-20").penalized(25, T0, Duration.ofSeconds(30)).tokens()).as("an existing deeper debt is kept")
				.isEqualByComparingTo("-20");
	}

	@Test
	void theStoredFormIsAFourDecimalNumberAndRoundTrips() {
		GatewayRateState state = GatewayRateState.create(1L);
		assertThat(state.getStatusTokens()).isNull();
		assertThat(state.statusBucket(25, T0).tokens()).as("an untouched row reads as a full bucket")
				.isEqualByComparingTo("5");

		state.storeStatusBucket(StatusBucket.of(tokens("-2.4"), T0.plusSeconds(1)));

		assertThat(state.getStatusTokens()).isEqualByComparingTo("-2.4000");
		assertThat(state.getStatusTokens().scale()).isEqualTo(4);
		assertThat(state.getStatusRefilledAt()).isEqualTo(T0.plusSeconds(1));
		assertThat(state.statusBucket(25, T0.plusSeconds(1)).tokens()).isEqualByComparingTo("-2.4");
	}
}
