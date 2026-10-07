package com.kodicia.billing.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Drives the worker deterministically (no scheduler, hand-moved clock). Deliberately NOT {@code @Transactional}:
 * claim, handler and settle must run in separate real database transactions, as in production.
 */
@SpringBootTest
@Import(OutboxWorkerTest.Config.class)
public class OutboxWorkerTest {

	static final Instant START = Instant.parse("2026-03-01T10:00:00Z");

	static class TestHandler implements OutboxJobHandler {
		volatile Function<OutboxJob, JobOutcome> behaviour = j -> JobOutcome.done();
		final List<Long> handled = new CopyOnWriteArrayList<>();
		final List<Boolean> transactionActive = new CopyOnWriteArrayList<>();
		final List<Long> exhausted = new CopyOnWriteArrayList<>();

		@Override
		public String type() {
			return "TEST";
		}

		@Override
		public JobOutcome handle(OutboxJob job) {
			handled.add(job.getAggregateId());
			transactionActive.add(TransactionSynchronizationManager.isActualTransactionActive());
			return behaviour.apply(job);
		}

		@Override
		public void onExhausted(OutboxJob job) {
			exhausted.add(job.getAggregateId());
		}

		void reset() {
			behaviour = j -> JobOutcome.done();
			handled.clear();
			transactionActive.clear();
			exhausted.clear();
		}
	}

	@TestConfiguration
	static class Config {
		@Bean
		TestHandler testHandler() {
			return new TestHandler();
		}

		@Bean
		@Primary
		MutableClock testClock() {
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
	TestHandler handler;
	@Autowired
	MutableClock clock;
	@Autowired
	PlatformTransactionManager transactionManager;
	@Autowired
	ApplicationContext context;

	@BeforeEach
	@AfterEach
	void clean() {
		jdbc.update("delete from outbox_jobs");
		clock.set(START);
		handler.reset();
	}

	private OutboxJob enqueue(long aggregateId) {
		return service.enqueue("TEST", aggregateId, null);
	}

	private OutboxJob reload(OutboxJob job) {
		return repository.findById(job.getId()).orElseThrow();
	}

	@Test
	void enqueueIsUniquePerTypeAndAggregate() {
		assertThat(service.enqueueIfAbsent("TEST", 1L)).isTrue();
		assertThat(service.enqueueIfAbsent("TEST", 1L)).isFalse();
		assertThat(service.enqueueIfAbsent("OTHER", 1L)).isTrue();
		assertThatThrownBy(() -> service.enqueue("TEST", 1L, null)).isInstanceOf(DataIntegrityViolationException.class);
		assertThat(repository.count()).isEqualTo(2);
	}

	@Test
	void newJobUsesConfiguredMaxAttemptsAndIsDueNow() {
		OutboxJob job = reload(enqueue(1L));
		assertThat(job.getMaxAttempts()).isEqualTo(8);
		assertThat(job.getNextAttemptAt()).isEqualTo(START);
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.PENDING);
	}

	@Test
	void successfulJobIsDone() {
		OutboxJob job = enqueue(1L);
		assertThat(worker.runOnce()).isEqualTo(1);
		assertThat(handler.handled).containsExactly(1L);
		OutboxJob after = reload(job);
		assertThat(after.getStatus()).isEqualTo(OutboxStatus.DONE);
		assertThat(after.getLockedAt()).isNull();
		assertThat(worker.runOnce()).isZero();
	}

	@Test
	void skippedOutcomeIsTerminalAndNotRetried() {
		OutboxJob job = enqueue(1L);
		handler.behaviour = j -> JobOutcome.skipped();
		worker.runOnce();
		assertThat(reload(job).getStatus()).isEqualTo(OutboxStatus.SKIPPED);
		clock.advance(Duration.ofDays(1));
		assertThat(worker.runOnce()).isZero();
	}

	@Test
	void jobsNotYetDueAreNotClaimed() {
		OutboxJob job = enqueue(1L);
		jdbc.update("update outbox_jobs set next_attempt_at = ? where id = ?",
				Timestamp.from(START.plusSeconds(60)), job.getId());
		assertThat(worker.runOnce()).isZero();
		clock.advance(Duration.ofSeconds(60));
		assertThat(worker.runOnce()).isEqualTo(1);
	}

	@Test
	void aJobIsClaimedOnlyOnce() {
		OutboxJob job = enqueue(1L);
		List<OutboxJob> first = service.claimDue();
		List<OutboxJob> second = service.claimDue();
		assertThat(first).extracting(OutboxJob::getId).containsExactly(job.getId());
		assertThat(second).isEmpty();
		OutboxJob after = reload(job);
		assertThat(after.getStatus()).isEqualTo(OutboxStatus.PROCESSING);
		assertThat(after.getLockedAt()).isNotNull();
	}

	@Test
	void claimSkipsRowsLockedByAnotherTransactionInsteadOfBlocking() throws Exception {
		OutboxJob job = enqueue(1L);
		OutboxJob other = enqueue(2L);
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		List<Long> racing = tx.execute(status -> {
			// Worker A holds row locks on the due jobs (select ... for update skip locked) and has not committed.
			List<Long> locked = jdbc.queryForList("select id from outbox_jobs where id = ? for update", Long.class,
					job.getId());
			assertThat(locked).containsExactly(job.getId());
			// Worker B, in another thread and connection, must not block nor take the locked row.
			CompletableFuture<List<OutboxJob>> b = CompletableFuture.supplyAsync(service::claimDue);
			try {
				List<OutboxJob> claimedByB = b.get(10, TimeUnit.SECONDS);
				return claimedByB.stream().map(OutboxJob::getId).toList();
			}
			catch (Exception e) {
				throw new IllegalStateException(e);
			}
			finally {
				status.setRollbackOnly();
			}
		});
		// B got exactly the other, unlocked job: never the one A had locked (lowest id, same due time).
		assertThat(racing).containsExactly(other.getId());
		// The locked job was never lost: it is still claimable once A released it.
		assertThat(service.claimDue()).extracting(OutboxJob::getId).containsExactly(job.getId());
		assertThat(service.claimDue()).isEmpty();
	}

	@Test
	void twoWorkersClaimingConcurrentlyNeverTakeTheSameJob() throws Exception {
		for (long i = 1; i <= 40; i++) {
			enqueue(i);
		}
		CompletableFuture<List<OutboxJob>> workerA = CompletableFuture.supplyAsync(service::claimDue);
		CompletableFuture<List<OutboxJob>> workerB = CompletableFuture.supplyAsync(service::claimDue);
		List<Long> a = workerA.get(20, TimeUnit.SECONDS).stream().map(OutboxJob::getId).toList();
		List<Long> b = workerB.get(20, TimeUnit.SECONDS).stream().map(OutboxJob::getId).toList();
		assertThat(java.util.Collections.disjoint(a, b)).as("no job claimed twice").isTrue();
		assertThat(a.size() + b.size()).isBetween(20, 40);
		assertThat(repository.findAll().stream().filter(j -> j.getStatus() == OutboxStatus.PROCESSING))
				.hasSize(a.size() + b.size());
	}

	@Test
	void claimHonoursBatchSizeAndOrdersByNextAttempt() {
		for (long i = 1; i <= 25; i++) {
			enqueue(i);
		}
		// Job 25 is the oldest due job and must be first.
		jdbc.update("update outbox_jobs set next_attempt_at = ? where aggregate_id = 25",
				Timestamp.from(START.minusSeconds(100)));
		List<OutboxJob> claimed = service.claimDue();
		assertThat(claimed).hasSize(20);
		assertThat(claimed.get(0).getAggregateId()).isEqualTo(25L);
		assertThat(repository.findAll().stream().filter(j -> j.getStatus() == OutboxStatus.PENDING)).hasSize(5);
	}

	@Test
	void transientFailuresFollowTheBackoffScheduleAndEndDead() {
		OutboxJob job = enqueue(7L);
		handler.behaviour = j -> JobOutcome.retry("gateway down");
		List<Duration> expected = List.of(Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofMinutes(2),
				Duration.ofMinutes(10), Duration.ofHours(1), Duration.ofHours(3), Duration.ofHours(6));
		for (int attempt = 1; attempt <= 7; attempt++) {
			assertThat(worker.runOnce()).isEqualTo(1);
			OutboxJob after = reload(job);
			assertThat(after.getStatus()).isEqualTo(OutboxStatus.PENDING);
			assertThat(after.getAttempts()).isEqualTo(attempt);
			Duration delay = expected.get(attempt - 1);
			assertThat(after.getNextAttemptAt()).isEqualTo(clock.instant().plus(delay));
			assertThat(after.getLastError()).isEqualTo("gateway down");
			clock.advance(delay.minusSeconds(1));
			assertThat(worker.runOnce()).as("not due one second early").isZero();
			clock.advance(Duration.ofSeconds(1));
		}
		assertThat(handler.exhausted).isEmpty();
		assertThat(worker.runOnce()).isEqualTo(1);
		OutboxJob dead = reload(job);
		assertThat(dead.getStatus()).isEqualTo(OutboxStatus.DEAD);
		assertThat(dead.getAttempts()).isEqualTo(8);
		assertThat(handler.exhausted).containsExactly(7L);
		assertThat(handler.handled).hasSize(8);
		clock.advance(Duration.ofDays(2));
		assertThat(worker.runOnce()).isZero();
	}

	@Test
	void handlerExceptionCountsAsRetryAndNeverStoresTheMessage() {
		OutboxJob job = enqueue(1L);
		handler.behaviour = j -> {
			throw new IllegalStateException("leaked-secret-token-123");
		};
		worker.runOnce();
		OutboxJob after = reload(job);
		assertThat(after.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(after.getAttempts()).isEqualTo(1);
		assertThat(after.getLastError()).contains("IllegalStateException").doesNotContain("leaked-secret-token-123");
	}

	@Test
	void oneFailingJobDoesNotStopTheBatch() {
		OutboxJob bad = enqueue(1L);
		OutboxJob good = enqueue(2L);
		handler.behaviour = j -> {
			if (j.getAggregateId() == 1L) {
				throw new IllegalStateException("x");
			}
			return JobOutcome.done();
		};
		assertThat(worker.runOnce()).isEqualTo(2);
		assertThat(reload(bad).getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(reload(good).getStatus()).isEqualTo(OutboxStatus.DONE);
	}

	@Test
	void unknownJobTypeGoesDeadWithAClearError() {
		OutboxJob job = service.enqueue("NOPE", 1L, null);
		worker.runOnce();
		OutboxJob after = reload(job);
		assertThat(after.getStatus()).isEqualTo(OutboxStatus.DEAD);
		assertThat(after.getLastError()).contains("No handler registered").contains("NOPE");
	}

	@Test
	void handlersNeverRunInsideADatabaseTransaction() {
		enqueue(1L);
		enqueue(2L);
		worker.runOnce();
		assertThat(handler.transactionActive).containsExactly(false, false);
	}

	@Test
	void staleProcessingJobIsRequeuedAsDoubtfulWithAttemptsUnchanged() {
		OutboxJob job = enqueue(1L);
		assertThat(service.claimDue()).hasSize(1);
		clock.advance(Duration.ofMinutes(4));
		assertThat(service.requeueStale()).as("a fresh lock is left alone").isZero();
		assertThat(reload(job).getStatus()).isEqualTo(OutboxStatus.PROCESSING);

		clock.advance(Duration.ofMinutes(2));
		assertThat(service.requeueStale()).isEqualTo(1);
		OutboxJob requeued = reload(job);
		assertThat(requeued.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(requeued.getAttempts()).isZero();
		assertThat(requeued.isDoubtful()).isTrue();
		assertThat(requeued.getLockedAt()).isNull();
		assertThat(requeued.getNextAttemptAt()).isEqualTo(clock.instant());

		handler.behaviour = j -> {
			assertThat(j.isDoubtful()).isTrue();
			return JobOutcome.done();
		};
		assertThat(worker.runOnce()).isEqualTo(1);
		assertThat(reload(job).getStatus()).isEqualTo(OutboxStatus.DONE);
	}

	@Test
	void aSlowWorkerCannotSettleAJobThatWasRecoveredAndReclaimed() {
		OutboxJob job = enqueue(1L);
		OutboxJob slowClaim = service.claimDue().get(0);
		clock.advance(Duration.ofMinutes(6));
		service.requeueStale();
		OutboxJob fastClaim = service.claimDue().get(0);
		assertThat(fastClaim.getId()).isEqualTo(slowClaim.getId());

		boolean settled = service.settle(slowClaim, JobOutcome.done(), j -> {
		});
		assertThat(settled).isFalse();
		assertThat(reload(job).getStatus()).isEqualTo(OutboxStatus.PROCESSING);
		assertThat(service.settle(fastClaim, JobOutcome.done(), j -> {
		})).isTrue();
		assertThat(reload(job).getStatus()).isEqualTo(OutboxStatus.DONE);
	}

	@Test
	void schedulerIsNotCreatedWhenDisabled() {
		assertThat(context.getBeanNamesForType(OutboxScheduler.class)).isEmpty();
	}
}
