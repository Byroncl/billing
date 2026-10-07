package com.kodicia.billing.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The per-job explicit retry delay and the job deadline (used by VERIFY). The default backoff of the other job types
 * is covered by OutboxWorkerTest and must not change.
 */
@SpringBootTest
@Import(OutboxExplicitDelayTest.Config.class)
public class OutboxExplicitDelayTest {

	static final Instant START = Instant.parse("2026-03-01T10:00:00Z");

	static class DelayedHandler implements OutboxJobHandler {
		volatile Function<OutboxJob, JobOutcome> behaviour = j -> JobOutcome.retry("wait", Duration.ofSeconds(7));
		final List<Long> exhausted = new CopyOnWriteArrayList<>();

		@Override
		public String type() {
			return "DELAYED";
		}

		@Override
		public JobOutcome handle(OutboxJob job) {
			return behaviour.apply(job);
		}

		@Override
		public void onExhausted(OutboxJob job) {
			exhausted.add(job.getAggregateId());
		}
	}

	@TestConfiguration
	static class Config {
		@Bean
		DelayedHandler delayedHandler() {
			return new DelayedHandler();
		}

		@Bean
		@Primary
		MutableClock delayClock() {
			return new MutableClock(START);
		}
	}

	@Autowired
	OutboxWorker worker;
	@Autowired
	OutboxService service;
	@Autowired
	OutboxJobRepository repository;
	@Autowired
	JdbcTemplate jdbc;
	@Autowired
	DelayedHandler handler;
	@Autowired
	MutableClock clock;

	@BeforeEach
	@AfterEach
	void clean() {
		jdbc.update("delete from outbox_jobs");
		clock.set(START);
		handler.exhausted.clear();
		handler.behaviour = j -> JobOutcome.retry("wait", Duration.ofSeconds(7));
	}

	private OutboxJob reload(OutboxJob job) {
		return repository.findById(job.getId()).orElseThrow();
	}

	// ---- domain ----

	@Test
	void aJobCanStartLaterAndCarryADeadline() {
		OutboxJob job = OutboxJob.create("D", 1L, null, 8, START, START.plusSeconds(5), START.plusSeconds(100));
		assertThat(job.getNextAttemptAt()).isEqualTo(START.plusSeconds(5));
		assertThat(job.getDeadlineAt()).isEqualTo(START.plusSeconds(100));
		assertThat(OutboxJob.create("D", 1L, null, 8, START).getDeadlineAt()).isNull();
	}

	@Test
	void anExplicitDelayWithADeadlineIsNotBoundedByMaxAttempts() {
		OutboxJob job = OutboxJob.create("D", 1L, null, 2, START, START, START.plus(Duration.ofHours(1)));
		for (int i = 0; i < 10; i++) {
			job.claim(START);
			assertThat(job.recordFailure(START.plusSeconds(i), "wait", Duration.ofSeconds(5))).isFalse();
			assertThat(job.getStatus()).isEqualTo(OutboxStatus.PENDING);
		}
		assertThat(job.getAttempts()).isEqualTo(10);
	}

	@Test
	void theDeadlineEndsTheJobAndClampsTheLastDelay() {
		Instant deadline = START.plusSeconds(100);
		OutboxJob job = OutboxJob.create("D", 1L, null, 8, START, START, deadline);
		job.claim(START);
		assertThat(job.recordFailure(START.plusSeconds(90), "wait", Duration.ofSeconds(30))).isFalse();
		assertThat(job.getNextAttemptAt()).as("never scheduled past the deadline").isEqualTo(deadline);
		job.claim(deadline);
		assertThat(job.recordFailure(deadline, "wait", Duration.ofSeconds(30))).isTrue();
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.DEAD);
	}

	@Test
	void jobsWithoutADeadlineKeepTheAttemptsLimit() {
		OutboxJob job = OutboxJob.create("D", 1L, null, 2, START);
		job.claim(START);
		assertThat(job.recordFailure(START, "x", Duration.ofSeconds(1))).isFalse();
		job.claim(START.plusSeconds(1));
		assertThat(job.recordFailure(START.plusSeconds(1), "x", Duration.ofSeconds(1))).isTrue();
	}

	@Test
	void onlyAPendingJobCanBeCancelled() {
		OutboxJob job = OutboxJob.create("D", 1L, null, 2, START);
		job.cancel(START);
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.SKIPPED);
		assertThatThrownBy(() -> job.cancel(START)).isInstanceOf(IllegalStateException.class);
		OutboxJob processing = OutboxJob.create("D", 2L, null, 2, START);
		processing.claim(START);
		assertThatThrownBy(() -> processing.cancel(START)).isInstanceOf(IllegalStateException.class);
	}

	@Test
	void retryOutcomeCarriesAnOptionalDelay() {
		assertThat(JobOutcome.retry("x").delay()).isNull();
		assertThat(JobOutcome.retry("x", Duration.ofSeconds(3)).delay()).isEqualTo(Duration.ofSeconds(3));
		assertThat(JobOutcome.done().delay()).isNull();
		assertThatThrownBy(() -> JobOutcome.retry("x", Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
	}

	// ---- service and worker ----

	@Test
	void enqueueWithFirstDelayAndDeadline() {
		OutboxJob job = reload(service.enqueue("DELAYED", 1L, null, 8, Duration.ofSeconds(5), START.plusSeconds(60)));
		assertThat(job.getNextAttemptAt()).isEqualTo(START.plusSeconds(5));
		assertThat(job.getDeadlineAt()).isEqualTo(START.plusSeconds(60));
		worker.runOnce();
		assertThat(reload(job).getAttempts()).as("not due yet").isZero();
		clock.advance(Duration.ofSeconds(5));
		worker.runOnce();
		assertThat(reload(job).getAttempts()).isEqualTo(1);
	}

	@Test
	void theWorkerUsesTheHandlersExplicitDelayInsteadOfTheDefaultBackoff() {
		OutboxJob job = service.enqueue("DELAYED", 1L, null, 8, Duration.ZERO, START.plusSeconds(600));
		worker.runOnce();
		OutboxJob after = reload(job);
		assertThat(after.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(after.getNextAttemptAt()).isEqualTo(START.plusSeconds(7));
		assertThat(after.getLastError()).isEqualTo("wait");
	}

	@Test
	void theDeadlineKillsTheJobAndRunsOnExhausted() {
		OutboxJob job = service.enqueue("DELAYED", 1L, null, 8, Duration.ZERO, START.plusSeconds(10));
		worker.runOnce();
		clock.advance(Duration.ofSeconds(10));
		worker.runOnce();
		assertThat(reload(job).getStatus()).isEqualTo(OutboxStatus.DEAD);
		assertThat(handler.exhausted).containsExactly(1L);
	}

	@Test
	void cancelPendingSkipsOnlyAPendingJob() {
		OutboxJob job = service.enqueue("DELAYED", 1L, null, 8, Duration.ofSeconds(5), START.plusSeconds(60));
		assertThat(service.cancelPending("DELAYED", 1L)).isTrue();
		assertThat(reload(job).getStatus()).isEqualTo(OutboxStatus.SKIPPED);
		assertThat(service.cancelPending("DELAYED", 1L)).isFalse();
		assertThat(service.cancelPending("DELAYED", 999L)).isFalse();
		clock.advance(Duration.ofMinutes(5));
		assertThat(worker.runOnce()).isZero();
	}

	@Test
	void defaultBackoffForJobsWithoutAnExplicitDelayIsUnchanged() {
		handler.behaviour = j -> JobOutcome.retry("plain");
		OutboxJob job = service.enqueue("DELAYED", 1L, null);
		worker.runOnce();
		assertThat(reload(job).getNextAttemptAt()).isEqualTo(START.plusSeconds(5));
		clock.advance(Duration.ofSeconds(5));
		worker.runOnce();
		assertThat(reload(job).getNextAttemptAt()).isEqualTo(START.plusSeconds(5 + 30));
	}
}
