package com.kodicia.billing.transactions.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The busy answer: one fixed sentence and a Retry-After of the wait rounded up, at least 1 and capped. */
class ProviderBusyExceptionTest {

	@Test
	void theMessageIsFixed() {
		assertThat(new ProviderBusyException(Duration.ofSeconds(70)).getMessage())
				.isEqualTo("The payment provider is busy. Please retry in a few seconds.");
		assertThat(ProviderBusyException.MESSAGE).isEqualTo("The payment provider is busy. Please retry in a few seconds.");
	}

	@Test
	void retryAfterIsTheWaitRoundedUp() {
		assertThat(new ProviderBusyException(Duration.ofMillis(200)).retryAfterSeconds()).isEqualTo(1);
		assertThat(new ProviderBusyException(Duration.ofMillis(12_300)).retryAfterSeconds()).isEqualTo(13);
		assertThat(new ProviderBusyException(Duration.ofSeconds(12)).retryAfterSeconds()).isEqualTo(12);
		assertThat(new ProviderBusyException(Duration.ofMillis(40_000)).retryAfterSeconds()).isEqualTo(40);
	}

	@Test
	void retryAfterIsAtLeastOneSecondAndCapped() {
		assertThat(new ProviderBusyException(Duration.ZERO).retryAfterSeconds()).isEqualTo(1);
		assertThat(new ProviderBusyException(Duration.ofSeconds(-5)).retryAfterSeconds()).isEqualTo(1);
		assertThat(ProviderBusyException.MAX_RETRY_AFTER_SECONDS).isEqualTo(60);
		assertThat(new ProviderBusyException(Duration.ofSeconds(60)).retryAfterSeconds()).isEqualTo(60);
		assertThat(new ProviderBusyException(Duration.ofMillis(60_001)).retryAfterSeconds()).isEqualTo(60);
		assertThat(new ProviderBusyException(Duration.ofHours(3)).retryAfterSeconds()).isEqualTo(60);
	}
}
