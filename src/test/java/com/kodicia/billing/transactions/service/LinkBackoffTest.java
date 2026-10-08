package com.kodicia.billing.transactions.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The backoff after a provider rate limit on link creation: 30 s, doubling, capped at 5 minutes. */
class LinkBackoffTest {

	@Test
	void startsAtThirtySecondsAndDoublesUpToTheCap() {
		assertThat(LinkBackoff.afterRateLimit(0)).isEqualTo(Duration.ofSeconds(30));
		assertThat(LinkBackoff.afterRateLimit(1)).isEqualTo(Duration.ofSeconds(60));
		assertThat(LinkBackoff.afterRateLimit(2)).isEqualTo(Duration.ofSeconds(120));
		assertThat(LinkBackoff.afterRateLimit(3)).isEqualTo(Duration.ofSeconds(240));
		assertThat(LinkBackoff.afterRateLimit(4)).as("capped").isEqualTo(Duration.ofSeconds(300));
		assertThat(LinkBackoff.afterRateLimit(5)).isEqualTo(Duration.ofSeconds(300));
	}

	@Test
	void theCapHoldsForAnyStepWithoutOverflow() {
		assertThat(LinkBackoff.MAX).isEqualTo(Duration.ofMinutes(5));
		assertThat(LinkBackoff.FIRST).isEqualTo(Duration.ofSeconds(30));
		assertThat(LinkBackoff.afterRateLimit(40)).isEqualTo(LinkBackoff.MAX);
		assertThat(LinkBackoff.afterRateLimit(Integer.MAX_VALUE)).isEqualTo(LinkBackoff.MAX);
	}

	@Test
	void aNegativeStepIsTheFirstStep() {
		assertThat(LinkBackoff.afterRateLimit(-3)).isEqualTo(Duration.ofSeconds(30));
	}
}
