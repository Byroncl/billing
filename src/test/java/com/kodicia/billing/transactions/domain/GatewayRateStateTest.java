package com.kodicia.billing.transactions.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** The slot arithmetic of the link queue, pure (no database): spacing, the next free slot and the reservation. */
class GatewayRateStateTest {

	private static final Instant NOW = Instant.parse("2026-10-07T10:00:00Z");

	@Test
	void theSpacingIsAMinuteDividedByTheBudgetRoundedUpToTheMicrosecond() {
		assertThat(GatewayRateState.spacing(25)).isEqualTo(Duration.ofMillis(2400));
		assertThat(GatewayRateState.spacing(60)).isEqualTo(Duration.ofSeconds(1));
		assertThat(GatewayRateState.spacing(1)).isEqualTo(Duration.ofSeconds(60));
		assertThat(GatewayRateState.spacing(6)).isEqualTo(Duration.ofSeconds(10));
		// 60 s / 7 = 8571428.57... microseconds: rounded UP, never down.
		assertThat(GatewayRateState.spacing(7)).isEqualTo(Duration.of(8_571_429, java.time.temporal.ChronoUnit.MICROS));
	}

	@Test
	void anyNumberOfSpacingsEqualToTheBudgetNeverFitsInLessThanAMinute() {
		for (int perMinute = 1; perMinute <= 200; perMinute++) {
			Duration all = GatewayRateState.spacing(perMinute).multipliedBy(perMinute);
			assertThat(all).as("%d per minute", perMinute).isGreaterThanOrEqualTo(Duration.ofSeconds(60));
			assertThat(all.minusSeconds(60).toNanos()).as("rounding stays below one microsecond per slot")
					.isLessThan(perMinute * 1_000L);
		}
	}

	@Test
	void aBudgetOfZeroOrLessHasNoSpacing() {
		assertThatThrownBy(() -> GatewayRateState.spacing(0)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> GatewayRateState.spacing(-3)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void theNextSlotIsNowWhenNothingIsReservedOrTheReservationIsInThePast() {
		GatewayRateState state = GatewayRateState.create(1L);
		assertThat(state.getNextLinkSlot()).isNull();
		assertThat(state.nextSlot(NOW)).isEqualTo(NOW);

		state.advance(NOW, Duration.ofSeconds(10));
		assertThat(state.nextSlot(NOW.plusSeconds(11))).isEqualTo(NOW.plusSeconds(11));
		assertThat(state.nextSlot(NOW.plusSeconds(10))).as("exactly at the free slot").isEqualTo(NOW.plusSeconds(10));
	}

	@Test
	void theNextSlotIsTheReservedOneWhileItIsInTheFuture() {
		GatewayRateState state = GatewayRateState.create(1L);
		state.advance(NOW, Duration.ofSeconds(10));
		assertThat(state.nextSlot(NOW)).isEqualTo(NOW.plusSeconds(10));
		assertThat(state.nextSlot(NOW.plusSeconds(3))).isEqualTo(NOW.plusSeconds(10));
	}

	@Test
	void asksForTheSlotDoNotReserveIt() {
		GatewayRateState state = GatewayRateState.create(1L);
		state.nextSlot(NOW);
		state.nextSlot(NOW);
		assertThat(state.getNextLinkSlot()).isNull();
	}

	@Test
	void advancingMovesTheFreeSlotOneSpacingPastTheTakenOne() {
		GatewayRateState state = GatewayRateState.create(1L);
		Duration spacing = GatewayRateState.spacing(25);
		Instant first = state.nextSlot(NOW);
		state.advance(first, spacing);
		Instant second = state.nextSlot(NOW);
		state.advance(second, spacing);
		Instant third = state.nextSlot(NOW);

		assertThat(first).isEqualTo(NOW);
		assertThat(second).isEqualTo(NOW.plusMillis(2400));
		assertThat(third).isEqualTo(NOW.plusMillis(4800));
		assertThat(state.getNextLinkSlot()).isEqualTo(NOW.plusMillis(4800));
	}

	@Test
	void theSlotIsRoundedUpToTheMicrosecondTheDatabaseKeeps() {
		GatewayRateState state = GatewayRateState.create(1L);
		Instant now = Instant.parse("2026-10-07T10:00:00.123456789Z");
		assertThat(state.nextSlot(now)).isEqualTo(Instant.parse("2026-10-07T10:00:00.123457Z"));
		Instant exact = Instant.parse("2026-10-07T10:00:00.123456Z");
		assertThat(state.nextSlot(exact)).isEqualTo(exact);
	}

	@Test
	void theStatusBucketColumnsStartEmptyForTheLaterBudget() {
		GatewayRateState state = GatewayRateState.create(7L);
		assertThat(state.getTenantGatewayId()).isEqualTo(7L);
		assertThat(state.getStatusTokens()).isNull();
		assertThat(state.getStatusRefilledAt()).isNull();
	}
}
