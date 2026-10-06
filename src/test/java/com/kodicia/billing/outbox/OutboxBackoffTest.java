package com.kodicia.billing.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class OutboxBackoffTest {

	@Test
	void defaultScheduleIsIndexedByAttemptAndTheLastValueRepeats() {
		OutboxBackoff backoff = OutboxBackoff.defaults();
		List<Duration> delays = IntStream.rangeClosed(1, 10).mapToObj(backoff::delayFor).toList();
		assertThat(delays).containsExactly(Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofMinutes(2),
				Duration.ofMinutes(10), Duration.ofHours(1), Duration.ofHours(3), Duration.ofHours(6),
				Duration.ofHours(12), Duration.ofHours(12), Duration.ofHours(12));
	}

	@Test
	void customScheduleIsHonoured() {
		OutboxBackoff backoff = new OutboxBackoff(List.of(Duration.ofSeconds(1), Duration.ofSeconds(2)));
		assertThat(backoff.delayFor(1)).isEqualTo(Duration.ofSeconds(1));
		assertThat(backoff.delayFor(2)).isEqualTo(Duration.ofSeconds(2));
		assertThat(backoff.delayFor(7)).isEqualTo(Duration.ofSeconds(2));
	}

	@Test
	void invalidInputIsRejected() {
		assertThatThrownBy(() -> new OutboxBackoff(List.of())).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new OutboxBackoff(null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> OutboxBackoff.defaults().delayFor(0)).isInstanceOf(IllegalArgumentException.class);
	}
}
