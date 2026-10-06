package com.kodicia.billing.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OutboxJobTest {

	private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");

	private static OutboxJob job(int maxAttempts) {
		return OutboxJob.create("CHARGE", 42L, null, maxAttempts, NOW);
	}

	@Test
	void newJobIsPendingAndDueImmediately() {
		OutboxJob job = job(3);
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(job.getType()).isEqualTo("CHARGE");
		assertThat(job.getAggregateId()).isEqualTo(42L);
		assertThat(job.getAttempts()).isZero();
		assertThat(job.getMaxAttempts()).isEqualTo(3);
		assertThat(job.getNextAttemptAt()).isEqualTo(NOW);
		assertThat(job.getLockedAt()).isNull();
		assertThat(job.isDoubtful()).isFalse();
		assertThat(job.getLastError()).isNull();
	}

	@Test
	void claimMovesToProcessingWithLock() {
		OutboxJob job = job(3);
		job.claim(NOW.plusSeconds(1));
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.PROCESSING);
		assertThat(job.getLockedAt()).isEqualTo(NOW.plusSeconds(1));
		assertThatThrownBy(() -> job.claim(NOW)).isInstanceOf(IllegalStateException.class);
	}

	@Test
	void doneAndSkippedAreTerminalAndReleaseTheLock() {
		OutboxJob done = job(3);
		done.claim(NOW);
		done.markDone(NOW.plusSeconds(1));
		assertThat(done.getStatus()).isEqualTo(OutboxStatus.DONE);
		assertThat(done.getLockedAt()).isNull();

		OutboxJob skipped = job(3);
		skipped.claim(NOW);
		skipped.markSkipped(NOW.plusSeconds(1));
		assertThat(skipped.getStatus()).isEqualTo(OutboxStatus.SKIPPED);
		assertThat(skipped.getLockedAt()).isNull();

		assertThatThrownBy(() -> job(3).markDone(NOW)).isInstanceOf(IllegalStateException.class);
	}

	@Test
	void failureReschedulesWithTheGivenDelayUntilAttemptsAreExhausted() {
		OutboxJob job = job(2);
		job.claim(NOW);
		boolean dead = job.recordFailure(NOW, "first", Duration.ofSeconds(5));
		assertThat(dead).isFalse();
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(job.getAttempts()).isEqualTo(1);
		assertThat(job.getNextAttemptAt()).isEqualTo(NOW.plusSeconds(5));
		assertThat(job.getLockedAt()).isNull();
		assertThat(job.getLastError()).isEqualTo("first");

		job.claim(NOW.plusSeconds(5));
		dead = job.recordFailure(NOW.plusSeconds(5), "second", Duration.ofSeconds(30));
		assertThat(dead).isTrue();
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.DEAD);
		assertThat(job.getAttempts()).isEqualTo(2);
		assertThat(job.getLastError()).isEqualTo("second");
	}

	@Test
	void lastErrorIsTruncatedTo500() {
		OutboxJob job = job(3);
		job.claim(NOW);
		job.recordFailure(NOW, "e".repeat(900), Duration.ofSeconds(5));
		assertThat(job.getLastError()).hasSize(500);
	}

	@Test
	void markDeadRecordsTheReason() {
		OutboxJob job = job(3);
		job.claim(NOW);
		job.markDead(NOW, "No handler");
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.DEAD);
		assertThat(job.getLastError()).isEqualTo("No handler");
	}

	@Test
	void staleRecoveryKeepsAttemptsAndFlagsDoubt() {
		OutboxJob job = job(3);
		job.claim(NOW);
		job.requeueStale(NOW.plusSeconds(600));
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(job.getAttempts()).isZero();
		assertThat(job.isDoubtful()).isTrue();
		assertThat(job.getLockedAt()).isNull();
		assertThat(job.getNextAttemptAt()).isEqualTo(NOW.plusSeconds(600));
		assertThatThrownBy(() -> job(3).requeueStale(NOW)).isInstanceOf(IllegalStateException.class);
	}

	@Test
	void toStringNeverShowsPayloadOrError() {
		OutboxJob job = OutboxJob.create("T", 1L, Map.of("k", "payload-secret"), 3, NOW);
		job.claim(NOW);
		job.recordFailure(NOW, "error-detail", Duration.ofSeconds(1));
		assertThat(job.toString()).doesNotContain("payload-secret").doesNotContain("error-detail");
	}
}
