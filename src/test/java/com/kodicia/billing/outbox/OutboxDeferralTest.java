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
 * A deferral is a retry that is NOT a failed attempt (used by the status-query budget): the job waits for its explicit
 * delay, its attempts counter and therefore its schedule stay where they were, and its deadline is unchanged. A deferral
 * of a job without a deadline counts as a failure, so nothing can be deferred forever.
 */
@SpringBootTest
@Import(OutboxDeferralTest.Config.class)
public class OutboxDeferralTest {

	static final Instant START = Instant.parse("2026-03-01T10:00:00Z");

	static class DeferringHandler implements OutboxJobHandler {
		volatile Function<OutboxJob, JobOutcome> behaviour = j -> JobOutcome.defer("budget", Duration.ofSeconds(7));
		final List<Long> exhausted = new CopyOnWriteArrayList<>();

		@Override
		public String type() {
			return "DEFERRING";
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
		DeferringHandler deferringHandler() {
			return new DeferringHandler();
		}

		@Bean
		@Primary
		MutableClock deferralClock() {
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
	DeferringHandler handler;
	@Autowired
	MutableClock clock;

	@BeforeEach
	@AfterEach
	void clean() {
		jdbc.update("delete from outbox_jobs");
		clock.set(START);
		handler.exhausted.clear();
		handler.behaviour = j -> JobOutcome.defer("budget", Duration.ofSeconds(7));
	}

	private OutboxJob reload(OutboxJob job) {
		return repository.findById(job.getId()).orElseThrow();
	}

	// ---- the outcome ----

	@Test
	void aDeferralIsARetryWithAnExplicitDelayThatDoesNotCountAsAnAttempt() {
		JobOutcome deferral = JobOutcome.defer("budget", Duration.ofSeconds(3));

		assertThat(deferral.kind()).isEqualTo(JobOutcome.Kind.RETRY);
		assertThat(deferral.delay()).isEqualTo(Duration.ofSeconds(3));
		assertThat(deferral.reason()).isEqualTo("budget");
		assertThat(deferral.deferral()).isTrue();
		assertThat(JobOutcome.retry("x", Duration.ofSeconds(3)).deferral()).isFalse();
		assertThat(JobOutcome.retry("x").deferral()).isFalse();
		assertThat(JobOutcome.done().deferral()).isFalse();
		assertThatThrownBy(() -> JobOutcome.defer("x", Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> JobOutcome.defer("x", null)).isInstanceOf(IllegalArgumentException.class);
	}

	// ---- the job ----

	@Test
	void deferringKeepsTheAttemptsAndMovesTheNextAttempt() {
		OutboxJob job = OutboxJob.create("D", 1L, null, 8, START, START, START.plus(Duration.ofHours(1)));
		job.claim(START);

		assertThat(job.recordDeferral(START.plusSeconds(1), "budget", Duration.ofSeconds(9))).isFalse();

		assertThat(job.getAttempts()).isZero();
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(job.getNextAttemptAt()).isEqualTo(START.plusSeconds(10));
		assertThat(job.getLastError()).isEqualTo("budget");
		assertThat(job.getLockedAt()).isNull();
		assertThat(job.getDeadlineAt()).isEqualTo(START.plus(Duration.ofHours(1)));
	}

	@Test
	void aDeferralIsNotBoundedByMaxAttemptsWhenTheJobHasADeadline() {
		OutboxJob job = OutboxJob.create("D", 1L, null, 1, START, START, START.plus(Duration.ofHours(1)));
		for (int i = 0; i < 20; i++) {
			job.claim(START);
			assertThat(job.recordDeferral(START.plusSeconds(i), "budget", Duration.ofSeconds(1))).isFalse();
		}
		assertThat(job.getAttempts()).isZero();
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.PENDING);
	}

	@Test
	void theDeadlineClampsTheLastDeferralAndEndsTheJob() {
		Instant deadline = START.plusSeconds(100);
		OutboxJob job = OutboxJob.create("D", 1L, null, 8, START, START, deadline);
		job.claim(START);
		assertThat(job.recordDeferral(START.plusSeconds(90), "budget", Duration.ofSeconds(60))).isFalse();
		assertThat(job.getNextAttemptAt()).as("never scheduled past the deadline").isEqualTo(deadline);

		job.claim(deadline);
		assertThat(job.recordDeferral(deadline, "budget", Duration.ofSeconds(60))).as("the deadline ends it").isTrue();
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.DEAD);
		assertThat(job.getAttempts()).isZero();
	}

	@Test
	void aJobWithoutADeadlineCountsADeferralAsAFailedAttempt() {
		OutboxJob job = OutboxJob.create("D", 1L, null, 2, START);
		job.claim(START);
		assertThat(job.recordDeferral(START, "budget", Duration.ofSeconds(1))).isFalse();
		assertThat(job.getAttempts()).isEqualTo(1);
		job.claim(START.plusSeconds(1));
		assertThat(job.recordDeferral(START.plusSeconds(1), "budget", Duration.ofSeconds(1))).as("attempts limit").isTrue();
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.DEAD);
	}

	// ---- service and worker ----

	@Test
	void theWorkerDefersWithTheExplicitDelayAndLeavesTheAttemptsAlone() {
		OutboxJob job = service.enqueue("DEFERRING", 1L, null, 8, Duration.ZERO, START.plusSeconds(600));

		worker.runOnce();

		OutboxJob after = reload(job);
		assertThat(after.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(after.getAttempts()).isZero();
		assertThat(after.getNextAttemptAt()).isEqualTo(START.plusSeconds(7));
		assertThat(after.getLastError()).isEqualTo("budget");
		assertThat(after.getDeadlineAt()).isEqualTo(START.plusSeconds(600));

		clock.advance(Duration.ofSeconds(7));
		worker.runOnce();
		assertThat(reload(job).getAttempts()).isZero();
		assertThat(reload(job).getNextAttemptAt()).isEqualTo(START.plusSeconds(14));
		assertThat(handler.exhausted).isEmpty();
	}

	@Test
	void theDeadlineStillKillsADeferredJobAndRunsOnExhausted() {
		OutboxJob job = service.enqueue("DEFERRING", 1L, null, 8, Duration.ZERO, START.plusSeconds(10));
		worker.runOnce();
		assertThat(reload(job).getNextAttemptAt()).isEqualTo(START.plusSeconds(7));
		clock.advance(Duration.ofSeconds(7));
		worker.runOnce();
		assertThat(reload(job).getNextAttemptAt()).as("clamped to the deadline").isEqualTo(START.plusSeconds(10));
		clock.advance(Duration.ofSeconds(3));
		worker.runOnce();

		assertThat(reload(job).getStatus()).isEqualTo(OutboxStatus.DEAD);
		assertThat(handler.exhausted).containsExactly(1L);
		assertThat(reload(job).getAttempts()).isZero();
	}

	@Test
	void aPlainRetryOfTheSameJobStillCountsAsAnAttempt() {
		handler.behaviour = j -> JobOutcome.retry("plain", Duration.ofSeconds(7));
		OutboxJob job = service.enqueue("DEFERRING", 1L, null, 8, Duration.ZERO, START.plusSeconds(600));

		worker.runOnce();

		assertThat(reload(job).getAttempts()).isEqualTo(1);
	}
}
