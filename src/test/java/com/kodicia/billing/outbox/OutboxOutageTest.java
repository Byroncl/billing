package com.kodicia.billing.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * A database failure while a job is being settled (the outage hits between claim and settle) must not escape the
 * worker and must not corrupt the job: it stays PROCESSING, the stale-lock recovery puts it back and the next tick
 * (after the database is back) processes it.
 */
@SpringBootTest
@Import(OutboxOutageTest.Config.class)
class OutboxOutageTest {

	static final Instant START = Instant.parse("2026-03-01T10:00:00Z");

	static class OutageHandler implements OutboxJobHandler {
		final List<Long> handled = new CopyOnWriteArrayList<>();

		@Override
		public String type() {
			return "OUTAGE";
		}

		@Override
		public JobOutcome handle(OutboxJob job) {
			handled.add(job.getAggregateId());
			return JobOutcome.done();
		}
	}

	@TestConfiguration
	static class Config {
		@Bean
		OutageHandler outageHandler() {
			return new OutageHandler();
		}

		@Bean
		@Primary
		MutableClock outageClock() {
			return new MutableClock(START);
		}
	}

	@Autowired
	OutboxWorker worker;
	@MockitoSpyBean
	OutboxService service;
	@Autowired
	OutboxJobRepository repository;
	@Autowired
	JdbcTemplate jdbc;
	@Autowired
	OutageHandler handler;
	@Autowired
	MutableClock clock;

	@BeforeEach
	@AfterEach
	void clean() {
		reset(service);
		jdbc.update("delete from outbox_jobs");
		clock.set(START);
		handler.handled.clear();
	}

	@Test
	void aSettleFailureDuringAnOutageLeavesTheJobRecoverableAndTheNextTickProcessesIt() {
		OutboxJob job = service.enqueue("OUTAGE", 1L, null);
		doThrow(new CannotGetJdbcConnectionException("db down", new SQLTransientConnectionException("down")))
				.when(service).settle(any(), any(), any());

		assertThat(worker.runOnce()).isEqualTo(1);

		assertThat(handler.handled).containsExactly(1L);
		assertThat(repository.findById(job.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PROCESSING);

		// The database is back; the stale lock is recovered (the reconciler tick does this in production).
		reset(service);
		clock.advance(Duration.ofMinutes(6));
		assertThat(service.requeueStale()).isEqualTo(1);
		assertThat(repository.findById(job.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PENDING);

		assertThat(worker.runOnce()).isEqualTo(1);
		assertThat(repository.findById(job.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.DONE);
	}

	@Test
	void aClaimFailureDuringAnOutagePropagatesToTheSchedulerWhichCatchesItAndResumes() {
		OutboxJob job = service.enqueue("OUTAGE", 2L, null);
		doThrow(new CannotGetJdbcConnectionException("db down", new SQLTransientConnectionException("down")))
				.when(service).claimDue();
		OutboxScheduler scheduler = new OutboxScheduler(worker);

		scheduler.poll();

		assertThat(repository.findById(job.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PENDING);
		reset(service);
		scheduler.poll();
		assertThat(repository.findById(job.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.DONE);
	}
}
