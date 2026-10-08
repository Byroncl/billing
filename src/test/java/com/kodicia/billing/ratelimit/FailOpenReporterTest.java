package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FailOpenReporterTest {

	@Test
	void logsOncePerIntervalWithTheClassNameOnlyAndCountsTheSuppressedOnes() {
		MutableClock clock = new MutableClock(Instant.parse("2026-05-01T12:00:00Z"));
		List<String> lines = new ArrayList<>();
		FailOpenReporter reporter = new FailOpenReporter(lines::add, clock, Duration.ofMinutes(1));
		RuntimeException failure = new IllegalStateException("alice@example.com 203.0.113.9 kod_SECRET");

		for (int i = 0; i < 10; i++) {
			reporter.report(failure);
			clock.advance(Duration.ofSeconds(1));
		}

		assertThat(lines).hasSize(1);
		assertThat(lines.get(0)).contains("IllegalStateException").doesNotContain("alice").doesNotContain("203.0.113.9")
				.doesNotContain("SECRET");

		clock.advance(Duration.ofMinutes(1));
		reporter.report(failure);

		assertThat(lines).hasSize(2);
		assertThat(lines.get(1)).contains("IllegalStateException").contains("9"); // 9 suppressed since the last line
	}
}
