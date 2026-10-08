package com.kodicia.billing.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** {@link OutboxJob#dueNow}: a pending job is made due now with a fixed reason, never earlier work and never a claimed job. */
class OutboxJobDueNowTest {

	private static final Instant T0 = Instant.parse("2026-10-07T10:00:00Z");

	private static OutboxJob job(Instant firstAttempt) {
		return OutboxJob.create("VERIFY", 1L, null, 1, T0, firstAttempt, T0.plus(Duration.ofHours(2)));
	}

	@Test
	void aLaterJobMovesToNowAndKeepsTheReason() {
		OutboxJob job = job(T0.plusSeconds(30));

		boolean moved = job.dueNow(T0.plusSeconds(1), "Provider notified");

		assertThat(moved).isTrue();
		assertThat(job.getNextAttemptAt()).isEqualTo(T0.plusSeconds(1));
		assertThat(job.getLastError()).isEqualTo("Provider notified");
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(job.getAttempts()).as("not an attempt").isZero();
		assertThat(job.getDeadlineAt()).as("the deadline is unchanged").isEqualTo(T0.plus(Duration.ofHours(2)));
		assertThat(job.getUpdatedAt()).isEqualTo(T0.plusSeconds(1));
	}

	@Test
	void aJobThatIsAlreadyDueIsNotMovedButStillGetsTheReason() {
		OutboxJob job = job(T0);

		boolean moved = job.dueNow(T0.plusSeconds(5), "Provider notified");

		assertThat(moved).isFalse();
		assertThat(job.getNextAttemptAt()).as("never moved earlier or later").isEqualTo(T0);
		assertThat(job.getLastError()).isEqualTo("Provider notified");
	}

	@Test
	void aClaimedJobIsRefused() {
		OutboxJob job = job(T0);
		job.claim(T0);

		assertThatThrownBy(() -> job.dueNow(T0, "Provider notified")).isInstanceOf(IllegalStateException.class);
		assertThat(job.getLastError()).isNull();
	}

	@Test
	void theReasonIsTruncatedLikeEveryOtherReason() {
		OutboxJob job = job(T0.plusSeconds(30));

		job.dueNow(T0, "x".repeat(OutboxJob.MAX_ERROR_LENGTH + 50));

		assertThat(job.getLastError()).hasSize(OutboxJob.MAX_ERROR_LENGTH);
	}
}
